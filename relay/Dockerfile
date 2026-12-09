# The relay has no dependencies and no build step: one Node process that forwards TCP.
FROM node:24-alpine

WORKDIR /app
COPY server.mjs ./

# The relay never writes to disk, so it runs as a non-root user with a read-only root.
USER node

ENV RELAY_CONTROL_PORT=8080
EXPOSE 8080

# The control API is a JSON-line protocol, not HTTP (an HTTP probe would get the provider's ICP
# notice on a mainland-China host), so the healthcheck speaks it directly.
HEALTHCHECK --interval=30s --timeout=5s --start-period=5s \
  CMD node -e "const s=require('net').connect(+process.env.RELAY_CONTROL_PORT||8080,'127.0.0.1',()=>s.write(JSON.stringify({op:'healthz',token:process.env.RELAY_TOKEN||''})+'\\n'));let b='';s.on('data',d=>{b+=d;if(b.includes('\\n')){s.destroy();process.exit(b.includes('\"ok\":true')?0:1)}});s.on('error',()=>process.exit(1));setTimeout(()=>process.exit(1),4000)"

ENTRYPOINT ["node", "server.mjs"]
