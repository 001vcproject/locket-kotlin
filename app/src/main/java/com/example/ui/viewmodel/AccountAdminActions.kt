package com.example.ui.viewmodel

import com.example.R
import com.example.core.account.*
import com.example.core.data.*
import com.example.core.notifications.LocketNotifications
import com.example.core.util.*
import com.example.modules.accounting.*
import com.example.modules.notebook.*
import com.example.modules.vault.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Account/admin/device actions extracted from LocketViewModel (M17).
 * Session-critical flows (sign-in, PIN, recovery, sign-out, sync, backup)
 * deliberately stay in LocketViewModel. Behavior unchanged, via [VmActionHost].
 */
class AccountAdminActions(private val host: VmActionHost) {

    fun updateProfileName(newName: String) {
        val accId = host.settings.value.activeAccountId ?: return
        host.scope.launch(Dispatchers.IO) {
            when (val res = host.container.accountAdminPort.updateProfile(accId, newName)) {
                is AppResult.Ok -> {
                    host.setProfile(res.value)
                    host.emitToast(host.string(R.string.toast_display_name_updated))
                }
                is AppResult.Err -> AppErrorHandler.show(res.error, host::emitToast)
            }
        }
    }

    fun createInvite(invitedEmail: String, onCreated: (String?, AppError?) -> Unit) {
        val accId = host.settings.value.activeAccountId ?: return
        host.scope.launch(Dispatchers.IO) {
            when (val res = host.container.accountAdminPort.createInvite(accId, invitedEmail)) {
                is AppResult.Ok -> {
                    host.refreshProfileAndAdminState()
                    onCreated(res.value.plainCodeOnce, null)
                }
                is AppResult.Err -> onCreated(null, res.error)
            }
        }
    }

    fun revokeInvite(inviteId: String) {
        val accId = host.settings.value.activeAccountId ?: return
        host.scope.launch(Dispatchers.IO) {
            when (val res = host.container.accountAdminPort.revokeInvite(accId, inviteId)) {
                is AppResult.Ok -> {
                    host.refreshProfileAndAdminState()
                    host.emitToast(host.string(R.string.toast_invite_revoked))
                }
                is AppResult.Err -> AppErrorHandler.show(res.error, host::emitToast)
            }
        }
    }

    fun renameDevice(deviceId: String, newName: String) {
        val accId = host.settings.value.activeAccountId ?: return
        host.scope.launch(Dispatchers.IO) {
            when (val res = host.container.deviceSessionPort.renameDevice(accId, deviceId, newName)) {
                is AppResult.Ok -> {
                    host.refreshProfileAndAdminState()
                    host.emitToast(host.string(R.string.toast_device_renamed))
                }
                is AppResult.Err -> AppErrorHandler.show(res.error, host::emitToast)
            }
        }
    }

    fun refreshDevices() {
        host.scope.launch(Dispatchers.IO) { host.refreshProfileAndAdminState() }
    }

    fun revokeDevice(deviceId: String, onSelfRevoked: () -> Unit = {}) {
        val accId = host.settings.value.activeAccountId ?: return
        val isSelf = deviceId == host.settings.value.activeDeviceId
        host.scope.launch(Dispatchers.IO) {
            when (val res = host.container.deviceSessionPort.revokeDevice(accId, deviceId)) {
                is AppResult.Ok -> {
                    if (isSelf) {
                        onSelfRevoked()
                        host.emitToast(AppError.DeviceRevoked.userMessageFa)
                    } else {
                        host.refreshProfileAndAdminState()
                        host.emitToast(host.string(R.string.toast_device_revoked))
                    }
                }
                is AppResult.Err -> AppErrorHandler.show(res.error, host::emitToast)
            }
        }
    }

    fun signOutEverywhere() {
        val accId = host.settings.value.activeAccountId ?: return
        val cur = host.settings.value.activeDeviceId
        host.scope.launch(Dispatchers.IO) {
            when (val res = host.container.deviceSessionPort.signOutEverywhere(accId, keepDeviceId = cur)) {
                is AppResult.Ok -> {
                    host.refreshProfileAndAdminState()
                    host.emitToast(host.string(R.string.toast_other_sessions_revoked))
                }
                is AppResult.Err -> AppErrorHandler.show(res.error, host::emitToast)
            }
        }
    }

    fun cleanupOldDevices(deviceIds: List<String>) {
        val accId = host.settings.value.activeAccountId ?: return
        val cur = host.settings.value.activeDeviceId
        val targets = deviceIds.distinct().filter { it.isNotBlank() && it != cur }
        if (targets.isEmpty()) return
        host.scope.launch(Dispatchers.IO) {
            var revoked = 0
            var failed = 0
            var lastError: AppError? = null
            for (id in targets) {
                when (val res = host.container.deviceSessionPort.revokeDevice(accId, id)) {
                    is AppResult.Ok -> revoked++
                    is AppResult.Err -> {
                        failed++
                        lastError = res.error
                    }
                }
            }
            host.refreshProfileAndAdminState()
            if (revoked > 0 && failed == 0) {
                host.emitToast("${PersianFormat.formatInt(revoked)} نشست قدیمی/تکراری پاک‌سازی شد.")
            } else if (revoked > 0) {
                host.emitToast("${PersianFormat.formatInt(revoked)} نشست پاک‌سازی شد؛ ${PersianFormat.formatInt(failed)} مورد ناموفق بود.")
            } else if (lastError != null) {
                AppErrorHandler.show(lastError, host::emitToast)
            }
        }
    }

    fun changePassword(current: String, next: String, onDone: (AppError?) -> Unit) {
        val accId = host.settings.value.activeAccountId ?: return
        host.scope.launch(Dispatchers.IO) {
            when (val res = host.container.authPort.changePassword(accId, current, next)) {
                is AppResult.Ok -> {
                    host.emitToast(host.string(R.string.toast_password_changed))
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }
}
