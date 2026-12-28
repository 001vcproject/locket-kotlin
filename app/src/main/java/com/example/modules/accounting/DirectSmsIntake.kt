package com.example.modules.accounting

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.example.LocketApplication
import com.example.core.data.AppSettingsStore
import com.example.core.data.LocketDatabase
import com.example.core.notifications.LocketNotifications
import com.example.core.util.SafeLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Direct Android SMS inbox source (for direct-installation builds where the user
 * explicitly grants READ_SMS). Gracefully returns empty if permission is denied
 * or no telephony provider exists.
 */
class DirectAndroidSmsSource(private val context: Context) : SmsSource {
    override val isDirectSmsEnabled: Boolean = true

    override val descriptionFa: String =
        "دریافت مستقیم پیامک‌های بانکی فعال است (نسخه نصب مستقیم). علاوه بر خواندن پیامک‌های ۳ ماه اخیر، اشتراک‌گذاری و چسباندن متن نیز همچنان در دسترس است."

    override suspend fun readMessagesInWindow(sinceMillis: Long): List<RawSmsInput> {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            SafeLogger.w("DirectSms", "READ_SMS not granted; skipping inbox scan")
            return emptyList()
        }

        val results = mutableListOf<RawSmsInput>()
        val projection = arrayOf(
            Telephony.Sms.Inbox.ADDRESS,
            Telephony.Sms.Inbox.BODY,
            Telephony.Sms.Inbox.DATE
        )
        val selection = "${Telephony.Sms.Inbox.DATE} >= ?"
        val selectionArgs = arrayOf(sinceMillis.toString())
        val sortOrder = "${Telephony.Sms.Inbox.DATE} ASC"

        try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.Inbox.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.Inbox.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.Inbox.DATE)
                while (cursor.moveToNext()) {
                    val sender = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis()
                    if (body.isNotBlank()) {
                        results.add(RawSmsInput(sender.ifBlank { "BANK" }, body, date))
                    }
                }
            }
        } catch (se: SecurityException) {
            SafeLogger.w("DirectSms", "READ_SMS denied at query time")
            return emptyList()
        } catch (t: Throwable) {
            SafeLogger.e("DirectSms", "Inbox query failed", t::class.simpleName)
            return emptyList()
        }
        return results
    }

    companion object {
        const val THREE_MONTHS_MS: Long = 90L * 24L * 60L * 60L * 1000L
    }
}

/**
 * Purely passive bank-SMS BroadcastReceiver registered at lowest priority (-999).
 *
 * Guarantees:
 * - Registered at lowest priority (-999) and NEVER calls abortBroadcast().
 * - Uses goAsync() with a bounded timeout and guaranteed finish() so Android does not kill the
 *   process before sealing the encrypted spool entry (T11).
 * - Combines multipart PDU segments per sender so long Iranian bank SMS messages parse intact.
 * - Respects settings.smsTrackingEnabled and never persists OTPs or personal SMS messages.
 */
class BankSmsBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val smsMessages = try {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        } catch (_: Throwable) {
            null
        } ?: return
        if (smsMessages.isEmpty()) return

        // Group multipart PDU segments by originating address while preserving earliest timestamp
        val grouped = linkedMapOf<String, Pair<StringBuilder, Long>>()
        for (msg in smsMessages) {
            val sender = msg.displayOriginatingAddress ?: msg.originatingAddress ?: "BANK"
            val bodyPart = msg.displayMessageBody ?: msg.messageBody ?: ""
            val ts = msg.timestampMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
            val entry = grouped[sender]
            if (entry == null) {
                grouped[sender] = StringBuilder(bodyPart) to ts
            } else {
                entry.first.append(bodyPart)
            }
        }
        val inputs = grouped.map { (sender, pair) ->
            RawSmsInput(sender = sender, body = pair.first.toString(), receivedAtMillis = pair.second)
        }.filter { it.body.isNotBlank() }
        if (inputs.isEmpty()) return

        // Lowest-priority (-999) passive listener: never aborts; bounds background save with goAsync().
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        receiverScope.launch {
            try {
                withTimeoutOrNull(8_000L) {
                    handleIncomingSms(appContext, inputs)
                }
            } catch (t: Throwable) {
                SafeLogger.e("BankSmsReceiver", "Passive SMS handling error", t::class.simpleName)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        /**
         * Processes passive incoming SMS batch cleanly without blocking delivery.
         * Extracted for deterministic unit/Robolectric testing of both locked and unlocked paths.
         */
        suspend fun handleIncomingSms(
            context: Context,
            inputs: List<RawSmsInput>,
            spoolOverride: LockedSmsSpool? = null
        ) {
            val settingsStore = AppSettingsStore(context)
            val settings = settingsStore.settings.value
            if (!settings.setupCompleted || !settings.smsTrackingEnabled) return

            // H-01: Never persist OTP payloads (including MerchantHintOnly raw bodies) in the spool.
            val spoolable = mutableListOf<RawSmsInput>()
            val inMemoryHintsOnly = mutableListOf<RawSmsInput>()
            for (sms in inputs) {
                when (IranianBankSmsParser.parse(sms.sender, sms.body, sms.receivedAtMillis)) {
                    is SmsParseOutcome.Ignored -> Unit
                    is SmsParseOutcome.MerchantHintOnly -> inMemoryHintsOnly.add(sms)
                    is SmsParseOutcome.Transaction,
                    is SmsParseOutcome.NeedsReview -> {
                        if (!IranianBankSmsParser.isOtpMessage(sms.body)) {
                            spoolable.add(sms)
                        }
                    }
                }
            }
            if (spoolable.isEmpty() && inMemoryHintsOnly.isEmpty()) return

            val app = context.applicationContext as? LocketApplication ?: return
            val container = app.container
            val openDb = LocketDatabase.getOpenInstanceOrNull()
            val repo = container.accountingRepository
            val accountId = settings.activeAccountId
            val targetSpool = spoolOverride ?: container.lockedSmsSpool

            // H-12: Always seal spoolable SMS to the encrypted spool FIRST so a crash,
            // timeout, or DB error while unlocked never drops a bank transaction.
            val spooledIds = spoolable.mapNotNull { sms -> targetSpool.enqueue(sms) }.toSet()

            if (openDb == null || repo == null || accountId.isNullOrBlank()) {
                // Database is locked: MerchantHintOnly is discarded (never spooled); bank SMS stay sealed.
                if (spooledIds.isNotEmpty()) {
                    SafeLogger.i("BankSmsReceiver", "Queued ${spooledIds.size} SMS in encrypted locked spool")
                }
                return
            }

            val batch = spoolable + inMemoryHintsOnly
            if (batch.isEmpty()) return

            val progress = repo.importMessages(
                accountId = accountId,
                messages = batch,
                windowSinceMillis = 0L,
                detectInternalTransfers = settings.detectInternalTransfers,
                autoSuggest = settings.autoCategorySuggestions,
                fullHistory = false,
                onTxRecorded = { tx ->
                    if (settings.silentTransactionNotifications) {
                        LocketNotifications.showSilentTransactionNotification(context, tx.id)
                    }
                }
            )
            if (spooledIds.isNotEmpty() && !progress.cancelled) {
                withContext(NonCancellable) {
                    targetSpool.removeByIds(spooledIds)
                }
            }
        }
    }
}
