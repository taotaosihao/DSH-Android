import { LlmError, ToolCallId, attributionHeaders } from '@deepseek-ai/dsh-llm'
import { randomUUID } from 'node:crypto'

const KIND = 'llm-service-lite-google-vertex-ai'

/** Keep signed Gemini parts bound to the route, model and unchanged durable blocks. */
function replayParts(message, options) {
  const source = message.source
  const state = source?.replayState
  if (source?.provider !== options.provider || source?.model !== options.model || state?.response?.kind !== KIND || state.response.version !== 1) return
  if (!Array.isArray(state.blocks) || state.blocks.length !== message.content.length) return
  for (const [i, entry] of state.blocks.entries()) {
    const block = message.content[i]
    if (entry?.type !== block.type || !Array.isArray(entry.parts)) return
    if (block.type === 'tool-call') {
      const call = entry.parts[0]?.functionCall
      if (call?.name !== block.name || JSON.stringify(call?.args ?? {}) !== block.arguments) return
    } else if (entry.parts.map(part => part.text ?? '').join('') !== block.text) return
  }
  return state.blocks.flatMap(entry => entry.parts)
}

export function googleRequest(profile, model, options, apiKey, versions, helpers) {
  const results = helpers.toolPairings(options.messages).results
  const emitted = new Set()
  const contents = []
  const system = options.system ? [{ text: options.system }] : []
  const mediaParts = blocks => blocks.flatMap(block => {
    if (block.type === 'text') return block.text ? [{ text: block.text }] : []
    if (block.type !== 'image') return []
    if (block.offloaded) return [{ text: helpers.offloadedImageText(block) }]
    const version = versions.get(block.attachment.attachmentId)
    if (!version) throw new LlmError('Google Vertex AI: missing prepared image', 'INVALID_CONFIG')
    return [{ inlineData: { mimeType: version.mediaType, data: Buffer.from(version.data).toString('base64') } }]
  })
  for (const message of options.messages) {
    if (message.role === 'system' || message.role === 'developer') {
      system.push(...mediaParts(message.content).filter(part => part.text))
    } else if (message.role === 'user') {
      const parts = mediaParts(message.content)
      if (parts.length) contents.push({ role: 'user', parts })
    } else if (message.role === 'assistant') {
      const calls = message.content.filter(block => block.type === 'tool-call' && !emitted.has(String(block.id)))
      const parts = replayParts(message, options) ?? message.content.flatMap(block => {
        if (block.type === 'text') return block.text ? [{ text: block.text }] : []
        if (block.type !== 'tool-call' || !calls.includes(block)) return []
        return [{ functionCall: { name: block.name, args: JSON.parse(block.arguments) } }]
      })
      if (parts.length) contents.push({ role: 'model', parts })
      if (calls.length) {
        const responses = []
        for (const call of calls) {
          emitted.add(String(call.id))
          const result = results.get(String(call.id))
          responses.push({ functionResponse: { name: call.name, response: { [result?.isError ? 'error' : 'output']: result?.text ?? 'Tool result missing: this call did not complete.' } } })
          responses.push(...mediaParts(result?.media ?? []))
        }
        contents.push({ role: 'user', parts: responses })
      }
    }
  }
  const tools = model.tools ? options.tools ?? [] : []
  const config = {
    maxOutputTokens: helpers.effectiveMaxTokens(profile, model, options),
    temperature: options.temperature ?? model.defaults.temperature,
    topP: model.defaults.topP,
    topK: model.defaults.topK,
    stopSequences: options.stop,
  }
  const effort = options.reasoningEffort
  if (effort !== undefined) {
    if (!['minimal', 'low', 'medium', 'high'].includes(effort)) throw new LlmError(`Google Vertex AI: unsupported thinking level ${effort}`, 'INVALID_CONFIG')
    config.thinkingConfig = { thinkingLevel: effort.toUpperCase(), includeThoughts: true }
  }
  const [publisher, ...name] = options.model.includes('/') ? options.model.split('/') : ['google', options.model]
  return {
    url: `${profile.baseURL.replace(/\/+$/u, '')}/v1/publishers/${encodeURIComponent(publisher)}/models/${encodeURIComponent(name.join('/'))}:streamGenerateContent?alt=sse`,
    headers: { ...attributionHeaders(), 'content-type': 'application/json', accept: 'text/event-stream', ...profile.headers, ...(apiKey ? { authorization: `Bearer ${apiKey}` } : {}) },
    body: JSON.stringify({ ...profile.extraBody, contents, ...(system.length ? { systemInstruction: { parts: system } } : {}), generationConfig: config,
      ...(tools.length ? { tools: [{ functionDeclarations: tools.map(tool => ({ name: tool.name, description: tool.description, parametersJsonSchema: tool.parameters })) }] } : {}) }),
  }
}

export async function* translateGoogleStream(events, classifyFailure) {
  const blocks = []
  let open
  let reason
  let usage
  let hasCalls = false
  function close() {
    if (!open) return
    const end = { type: 'block-end', index: open.index, block: open.block }
    open = undefined
    return end
  }
  for await (const raw of events) {
    if (raw.error) throw classifyFailure(raw, raw.error.code)
    if (raw.usageMetadata) usage = raw.usageMetadata
    if (raw.promptFeedback?.blockReason) throw new LlmError(`Google Vertex AI: ${raw.promptFeedback.blockReason}`, 'INVALID_REQUEST')
    const candidate = raw.candidates?.[0]
    if (!candidate) continue
    if (candidate.finishReason) reason = candidate.finishReason
    for (const part of candidate.content?.parts ?? []) {
      if (part.functionCall) {
        const end = close()
        if (end) yield end
        const call = part.functionCall
        if (typeof call.name !== 'string' || !call.name) throw new LlmError('Google Vertex AI: invalid function call', 'MALFORMED_RESPONSE')
        const index = blocks.length
        const id = ToolCallId(call.id ?? randomUUID())
        const args = JSON.stringify(call.args ?? {})
        blocks.push({ type: 'tool-call', parts: [part] })
        hasCalls = true
        yield { type: 'block-start', index, blockType: 'tool-call' }
        yield { type: 'tool-call-delta', index, id, name: call.name, argumentsDelta: args }
        yield { type: 'block-end', index, block: { type: 'tool-call', id, name: call.name, arguments: args } }
      } else if (typeof part.text === 'string') {
        const type = part.thought ? 'reasoning' : 'text'
        if (open?.block.type !== type) {
          const end = close()
          if (end) yield end
          open = { index: blocks.length, block: { type, text: '' } }
          blocks.push({ type, parts: [] })
          yield { type: 'block-start', index: open.index, blockType: type }
        }
        blocks[open.index].parts.push(part)
        open.block.text += part.text
        if (part.text) yield { type: `${type}-delta`, index: open.index, text: part.text }
      } else if (part.thoughtSignature && blocks.length) {
        blocks.at(-1).parts.push(part)
      } else {
        throw new LlmError('Google Vertex AI: unsupported response part', 'UNSUPPORTED_CONTENT')
      }
    }
  }
  const end = close()
  if (end) yield end
  if (!reason) throw new LlmError('Google Vertex AI: stream ended before a finish reason', 'TRANSPORT')
  if (!['STOP', 'MAX_TOKENS'].includes(reason)) throw new LlmError(`Google Vertex AI: ${reason}`, 'INVALID_REQUEST')
  if (!blocks.length) throw new LlmError('Google Vertex AI: response carried no content', 'EMPTY_RESPONSE')
  if (usage) {
    const prompt = usage.promptTokenCount ?? 0
    const cached = usage.cachedContentTokenCount ?? 0
    const output = (usage.candidatesTokenCount ?? 0) + (usage.thoughtsTokenCount ?? 0)
    const total = usage.totalTokenCount ?? prompt + output
    if (![prompt, cached, output, total].every(n => Number.isSafeInteger(n) && n >= 0) || cached > prompt) throw new LlmError('Google Vertex AI: invalid token usage', 'MALFORMED_RESPONSE')
    yield { type: 'usage', usage: { inputTokens: prompt - cached, outputTokens: output, totalTokens: total, cacheReadTokens: cached, cacheWriteTokens: 0 } }
  }
  yield { type: 'finish', reason: { kind: reason === 'MAX_TOKENS' ? 'max-tokens' : hasCalls ? 'tool-calls' : 'stop' },
    replayState: { response: { kind: KIND, version: 1 }, blocks } }
}
