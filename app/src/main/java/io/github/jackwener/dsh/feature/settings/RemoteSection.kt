package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.RemoteHost
import io.github.jackwener.dsh.core.data.RelayConfig
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.remote.RemoteLink

/**
 * 设置 → 远程主机: pair a computer over SSH and drive the dsh sessions on it.
 *
 * One card of Host rows; each row shows what its link is doing (连接 / 已连接 / the failure) and owns
 * its actions, so the user always sees whether the phone can reach that computer right now.
 */
@Composable
fun RemoteSection(vm: RemoteViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val hosts by vm.hosts.collectAsStateWithLifecycle()
    val links by vm.links.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val relays by vm.relayList.collectAsStateWithLifecycle()
    val relayStates by vm.relayStates.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<RemoteHost?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<RemoteHost?>(null) }
    var editingRelay by remember { mutableStateOf<RelayConfig?>(null) }
    var creatingRelay by remember { mutableStateOf(false) }
    var deletingRelay by remember { mutableStateOf<RelayConfig?>(null) }

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.remote_hosts_hint), style = DshType.xs13, color = c.labelTertiary)

        SettingsCard {
            if (hosts.isEmpty()) {
                SettingsRow(stringResource(R.string.remote_no_hosts), divider = false)
            } else {
                hosts.forEachIndexed { i, host ->
                    HostRow(
                        host = host,
                        link = links[host.id] ?: RemoteLink.Idle,
                        busy = busy[host.id],
                        onEdit = { editing = host },
                        onDelete = { deleting = host },
                        onTest = { vm.test(host) },
                        onConnect = { vm.connect(host) },
                        onDisconnect = { vm.disconnect(host.id) },
                        divider = i > 0,
                    )
                }
            }
        }

        SettingsCard {
            SettingsRow(
                stringResource(R.string.remote_add),
                description = stringResource(R.string.remote_target_hint),
                divider = false,
                onClick = { creating = true },
                leading = { DIcon(R.drawable.dsw_plus_outline, size = 18.dp, tint = c.labelSecondary) },
                trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) },
            )
        }

        // 中继: used only when a computer is not reachable on this LAN (see RemoteRouter).
        SettingsCard {
            if (relays.isEmpty()) {
                SettingsRow(stringResource(R.string.remote_no_relays), divider = true)
            }
            relays.forEachIndexed { i, relay ->
                RelayRow(
                    relay = relay,
                    status = relayStates[relay.id],
                    onTest = { vm.testRelay(relay) },
                    onEdit = { editingRelay = relay },
                    onDelete = { deletingRelay = relay },
                    divider = i > 0,
                )
            }
            SettingsRow(
                stringResource(R.string.remote_add_relay),
                description = stringResource(R.string.remote_add_relay_desc),
                divider = relays.isNotEmpty(),
                onClick = { creatingRelay = true },
                leading = { DIcon(R.drawable.dsw_plus_outline, size = 18.dp, tint = c.labelSecondary) },
                trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) },
            )
        }
    }

    if (creatingRelay || editingRelay != null) {
        RelayEditor(
            relay = editingRelay,
            suggestedId = vm.newRelayId(),
            onDismiss = { creatingRelay = false; editingRelay = null },
            onSave = { r ->
                vm.saveRelay(r)
                creatingRelay = false
                editingRelay = null
            },
        )
    }

    deletingRelay?.let { relay ->
        DDialog({ deletingRelay = null }, stringResource(R.string.remote_delete), buttons = {
            DButton(stringResource(R.string.cancel), { deletingRelay = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.delete), {
                vm.deleteRelay(relay.id)
                deletingRelay = null
            }, variant = BtnVariant.Danger)
        }) {
            Text(stringResource(R.string.remote_delete_relay_body, relay.name), style = DshType.s14, color = c.labelSecondary)
        }
    }

    if (creating || editing != null) {
        val host = editing
        HostEditor(
            host = host,
            relays = relays,
            onDismiss = { creating = false; editing = null },
            onSave = { h ->
                vm.save(h)
                creating = false
                editing = null
            },
        )
    }

    deleting?.let { host ->
        DDialog({ deleting = null }, stringResource(R.string.remote_delete), buttons = {
            DButton(stringResource(R.string.cancel), { deleting = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.delete), {
                vm.delete(host.id)
                deleting = null
            }, variant = BtnVariant.Danger)
        }) {
            Text(stringResource(R.string.remote_delete_body, host.name), style = DshType.s14, color = c.labelSecondary)
        }
    }
}

/** One Host row: name + destination, its link state, and the actions that change it. */
@Composable
private fun HostRow(
    host: RemoteHost,
    link: RemoteLink,
    busy: io.github.jackwener.dsh.feature.settings.RemoteBusy?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onTest: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    divider: Boolean,
) {
    val c = Dsh.colors
    var menu by remember { mutableStateOf(false) }
    val testing = busy?.testing == true
    val connecting = busy?.connecting == true
    SettingsRow(
        title = host.name,
        description = buildString {
            append(host.destination)
            host.port?.let { append(" · ssh " + it) }
            busy?.version?.let { append(" · " + it) }
        },
        divider = divider,
        onClick = onEdit,
        leading = {
            when {
                testing || connecting -> Spinner(14.dp, c.labelTertiary)
                link is RemoteLink.Connected -> Box(Modifier.size(8.dp).background(c.success, androidx.compose.foundation.shape.CircleShape))
                link is RemoteLink.Failed -> Box(Modifier.size(8.dp).background(c.warn, androidx.compose.foundation.shape.CircleShape))
                else -> DIcon(R.drawable.dsw_monitorphone_outline, size = 18.dp, tint = c.labelSecondary)
            }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    testing -> Text(stringResource(R.string.remote_testing), style = DshType.tiny10, color = c.labelTertiary)
                    connecting -> Text(stringResource(R.string.remote_connecting), style = DshType.tiny10, color = c.labelTertiary)
                    link is RemoteLink.Connected -> {
                        Tag(stringResource(R.string.remote_connected), Tone.Success)
                        Spacer(Modifier.width(4.dp))
                        DButton(stringResource(R.string.remote_disconnect), onDisconnect, variant = BtnVariant.Outline)
                    }
                    else -> DButton(stringResource(R.string.remote_connect), onConnect, variant = BtnVariant.Outline)
                }
                IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, size = 36.dp, iconSize = 14.dp, tint = c.labelTertiary,
                    contentDescription = stringResource(R.string.more_actions))
            }
        },
    )
    // The failure reason belongs to the row that failed, under its own actions.
    if (link is RemoteLink.Failed) {
        Text(
            link.message,
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            style = DshType.xs13, color = c.warnLabel, maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
    }
    DMenu(menu, { menu = false }) {
        MenuItem(stringResource(R.string.remote_test), { menu = false; onTest() }, R.drawable.dsw_link_outline)
        MenuItem(stringResource(R.string.remote_edit), { menu = false; onEdit() }, R.drawable.dsw_edit_outline)
        MenuItem(stringResource(R.string.remote_delete), { menu = false; onDelete() }, R.drawable.dsw_trash_outline, danger = true)
    }
}

/** The add / edit sheet: the fields ssh and dsh need, nothing else. */
@Composable
private fun HostEditor(
    host: RemoteHost?,
    relays: List<RelayConfig>,
    onDismiss: () -> Unit,
    onSave: (RemoteHost) -> Unit,
) {
    val c = Dsh.colors
    var name by remember { mutableStateOf(host?.name ?: "") }
    var target by remember { mutableStateOf(host?.target ?: "") }
    var port by remember { mutableStateOf(host?.port?.toString() ?: "") }
    var dshHome by remember { mutableStateOf(host?.remoteDshHome ?: "") }
    var relayId by remember { mutableStateOf(host?.relayId) }
    val portNumber = port.trim().toIntOrNull()
    val portError = port.isNotBlank() && (portNumber == null || portNumber !in 1..65535)
    val canSave = name.isNotBlank() && target.isNotBlank() && !portError
    DDialog({ onDismiss() }, stringResource(if (host == null) R.string.remote_add else R.string.remote_edit), buttons = {
        DButton(stringResource(R.string.cancel), onDismiss, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.save), {
            if (!canSave) return@DButton
            onSave(
                RemoteHost(
                    id = host?.id ?: java.util.UUID.randomUUID().toString(),
                    name = name.trim(),
                    target = target.trim(),
                    port = portNumber,
                    remoteDshHome = dshHome.trim().takeIf { it.isNotEmpty() },
                    relayId = relayId?.takeIf { it.isNotBlank() },
                )
            )
        }, enabled = canSave)
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(stringResource(R.string.remote_name)) { DInput(name, { name = it }, placeholder = stringResource(R.string.remote_target_hint)) }
            Field(stringResource(R.string.remote_target)) { DInput(target, { target = it }, placeholder = "user@host") }
            Field(stringResource(R.string.remote_port)) {
                DInput(port, { v -> port = v.filter(Char::isDigit).take(5) }, placeholder = "3080",
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
            }
            Field(stringResource(R.string.remote_dsh_home)) { DInput(dshHome, { dshHome = it }, placeholder = "~/.dsh") }
            Field(stringResource(R.string.remote_relay_pick)) {
                RelayPicker(
                    selected = relayId,
                    relays = relays,
                    onPick = { relayId = it },
                )
            }
            if (portError) Text(stringResource(R.string.remote_err_port), style = DshType.xs13, color = c.warnLabel)
        }
    }
}

/** Which relay this Host falls back to (none = direct only). */
@Composable
private fun RelayPicker(selected: String?, relays: List<RelayConfig>, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val c = Dsh.colors
    val label = relays.firstOrNull { it.id == selected }?.name ?: stringResource(R.string.remote_relay_none)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SettingsCard {
            SettingsRow(
                title = label,
                description = if (selected == null) stringResource(R.string.remote_relay_none_desc) else null,
                divider = false,
                onClick = { open = true },
                trailing = { DIcon(R.drawable.dsw_chevron_down_outline, size = 14.dp, tint = c.labelTertiary) },
            )
        }
        DMenu(open, { open = false }) {
            MenuItem(stringResource(R.string.remote_relay_none), {
                open = false
                onPick(null)
            }, R.drawable.dsw_close_outline, selected = selected == null)
            relays.forEach { relay ->
                MenuItem(relay.name, {
                    open = false
                    onPick(relay.id)
                }, R.drawable.dsw_link_outline, selected = relay.id == selected)
            }
        }
    }
}

/** One relay row: address, control port, and its test result (a relay is not a Host link). */
@Composable
private fun RelayRow(
    relay: RelayConfig,
    status: RelayStatus?,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    divider: Boolean,
) {
    val c = Dsh.colors
    var menu by remember { mutableStateOf(false) }
    val testing = status?.testing == true
    SettingsRow(
        title = relay.name,
        description = relay.host + " · " + relay.port + (status?.note?.let { " · " + it } ?: ""),
        divider = divider,
        onClick = onEdit,
        leading = {
            when {
                testing -> Spinner(14.dp, c.labelTertiary)
                status?.error != null -> Box(Modifier.size(8.dp).background(c.warn, androidx.compose.foundation.shape.CircleShape))
                status?.note != null -> Box(Modifier.size(8.dp).background(c.success, androidx.compose.foundation.shape.CircleShape))
                else -> DIcon(R.drawable.dsw_link_outline, size = 18.dp, tint = c.labelSecondary)
            }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (testing) {
                    Text(stringResource(R.string.remote_testing), style = DshType.tiny10, color = c.labelTertiary)
                } else {
                    DButton(stringResource(R.string.remote_test), onTest, variant = BtnVariant.Outline)
                }
                IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, size = 36.dp, iconSize = 14.dp, tint = c.labelTertiary,
                    contentDescription = stringResource(R.string.more_actions))
            }
        },
    )
    // A failed test says why, under its own row.
    status?.error?.let { message ->
        Text(
            message,
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            style = DshType.xs13, color = c.warnLabel, maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
    }
    DMenu(menu, { menu = false }) {
        MenuItem(stringResource(R.string.remote_test), { menu = false; onTest() }, R.drawable.dsw_link_outline)
        MenuItem(stringResource(R.string.remote_edit), { menu = false; onEdit() }, R.drawable.dsw_edit_outline)
        MenuItem(stringResource(R.string.remote_delete), { menu = false; onDelete() }, R.drawable.dsw_trash_outline, danger = true)
    }
}

/** The add / edit dialog for a relay: where it is, and the token both sides share. */
@Composable
private fun RelayEditor(
    relay: RelayConfig?,
    suggestedId: String,
    onDismiss: () -> Unit,
    onSave: (RelayConfig) -> Unit,
) {
    val c = Dsh.colors
    var name by remember { mutableStateOf(relay?.name ?: "") }
    var host by remember { mutableStateOf(relay?.host ?: "") }
    var port by remember { mutableStateOf(relay?.port?.toString() ?: "8080") }
    var token by remember { mutableStateOf(relay?.token ?: "") }
    val portNumber = port.trim().toIntOrNull()
    val portError = port.isNotBlank() && (portNumber == null || portNumber !in 1..65535)
    val canSave = name.isNotBlank() && host.isNotBlank() && token.isNotBlank() && !portError
    var testing by remember { mutableStateOf(false) }
    var testNote by remember { mutableStateOf<String?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }
    val vm: RemoteViewModel = hiltViewModel()

    /** Checks what is typed, without saving: the same `healthz` the row uses. */
    fun testDraft() {
        if (!canSave) return
        testing = true
        testError = null
        testNote = null
        val draft = RelayConfig(
            id = relay?.id ?: suggestedId,
            name = name.trim(),
            host = host.trim(),
            port = portNumber ?: 8080,
            token = token.trim(),
        )
        vm.testRelay(draft)
    }

    DDialog({ onDismiss() }, stringResource(if (relay == null) R.string.remote_add_relay else R.string.remote_edit_relay), buttons = {
        DButton(stringResource(R.string.cancel), onDismiss, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.save), {
            if (!canSave) return@DButton
            onSave(
                RelayConfig(
                    id = relay?.id ?: suggestedId,
                    name = name.trim(),
                    host = host.trim(),
                    port = portNumber ?: 8080,
                    token = token.trim(),
                )
            )
        }, enabled = canSave)
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(stringResource(R.string.remote_name)) { DInput(name, { name = it }, placeholder = "我的中继") }
            Field(stringResource(R.string.remote_relay_host)) {
                DInput(host, { host = it }, placeholder = "relay.example.com", keyboardType = KeyboardType.Uri)
            }
            Field(stringResource(R.string.remote_relay_port)) {
                DInput(port, { v -> port = v.filter(Char::isDigit).take(5) }, placeholder = "8080", keyboardType = KeyboardType.Number)
            }
            Field(stringResource(R.string.remote_relay_token)) {
                DInput(token, { token = it }, placeholder = "openssl rand -hex 32", secret = true)
            }
            Text(stringResource(R.string.remote_relay_hint), style = DshType.xs13, color = c.labelTertiary)
            if (portError) Text(stringResource(R.string.remote_err_port), style = DshType.xs13, color = c.warnLabel)
            // The draft's own test result (it has no row yet, so it cannot show one).
            val draft = vm.relayStates.collectAsStateWithLifecycle().value[relay?.id ?: suggestedId]
            if (draft?.testing == true) {
                Text(stringResource(R.string.remote_testing), style = DshType.xs13, color = c.labelTertiary)
            }
            draft?.note?.let { Text(it, style = DshType.xs13, color = c.success) }
            draft?.error?.let { Text(it, style = DshType.xs13, color = c.warnLabel) }
            // A test result belongs to this dialog: the draft is not saved, so the row cannot show it.
            val draftId = relay?.id ?: suggestedId
            val draftStatus = vm.relayStates.collectAsStateWithLifecycle().value[draftId]
            if (testing || draftStatus?.testing == true) {
                Text(stringResource(R.string.remote_testing), style = DshType.xs13, color = c.labelTertiary)
            }
            draftStatus?.note?.let { Text(it, style = DshType.xs13, color = c.success) }
            draftStatus?.error?.let { Text(it, style = DshType.xs13, color = c.warnLabel) }
        }
    }
}

@Composable
private fun Field(label: String, input: @Composable () -> Unit) {
    val c = Dsh.colors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = DshType.xs13m, color = c.labelSecondary)
        input()
    }
}
