package com.example.modules.accounting

import com.example.core.crypto.CryptoEngine
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.PersianFormat
import java.util.Calendar

enum class TxDirection { IN, OUT, NEUTRAL }

/** Parsed bank transaction (strictly NO raw SMS text, NO OTP code, NO full account number). */
data class ParsedBankTransaction(
    val bankId: String,
    val direction: TxDirection,
    val amountRial: Long,
    val resultingBalanceRial: Long?,
    val feeRial: Long,
    val maskedTail: String?,
    val occurredAtMillis: Long,
    val arrivalAtMillis: Long,
    val txType: String,
    val channel: String,
    val merchantOrCounterparty: String,
    val fingerprint: String
)

/** Ephemeral merchant hint from OTP SMS — strictly NO OTP code field exists! */
data class OtpMerchantHint(
    val merchantName: String,
    val amountRial: Long?,
    val createdAtMillis: Long
)

data class ReviewCandidate(
    val senderAddress: String,
    val bankIdHint: String?,
    val extractedAmountRial: Long?,
    val extractedBalanceRial: Long?,
    val extractedTail: String?,
    val reasonFa: String,
    val receivedAtMillis: Long
)

sealed interface SmsParseOutcome {
    data class Transaction(val tx: ParsedBankTransaction) : SmsParseOutcome
    data class MerchantHintOnly(val hint: OtpMerchantHint) : SmsParseOutcome
    data class NeedsReview(val candidate: ReviewCandidate) : SmsParseOutcome
    data object Ignored : SmsParseOutcome
}

/**
 * Smart, trap-resistant generic parser for Iranian bank SMS messages.
 *
 * Security & privacy guarantees:
 * - Never crashes on unknown/malformed input.
 * - Never stores or returns OTP codes (including glued forms like "code123456" / "رمز123456").
 * - Never returns raw SMS text or full card/account numbers (last 4 digits only).
 * - Handles all 31 Iranian banks + Blu + Dima + legacy Ansar/Ghavamin -> Sepah.
 */
object IranianBankSmsParser {

    private val PROMO_LINK_REGEX = Regex("(?i)(https?://|www\\.|bit\\.ly|\\.ir/|\\.com/|تخفیف|قرعه کشی|جشنواره|تبلیغ|لینک)")
    private val SERVICE_ONLY_REGEX = Regex("(خوش امدید|ورود به|وارد شد|تحویل کارت|صدور کارت|رمز دوم|تغییر رمز|فعال شد|غیرفعال شد|به سامانه)")
    // Login / welcome notices. normalizePersian() folds «آ» into «ا», so match both.
    private val LOGIN_NOTICE_REGEX = Regex("(خوش ?[آا]مدید|وارد [^\\n]{0,40}شده)")
    private val MONEY_EVIDENCE_REGEX = Regex("(مانده|موجودی|واریز|برداشت|خرید|ریال|تومان|تومن)")
    // One-time code token: plain 4-8 digits, or grouped (123 456 / 1234-5678).
    // Commas are deliberately excluded so amounts never look like codes.
    private const val OTP_CODE = "(?:\\d{4,8}|\\d{3}[ \\-]\\d{3}|\\d{4}[ \\-]\\d{4})"
    private val OTP_REGEX = Regex(
        "(?i)(?:" +
            // رمز عبور شما / رمز یکبار مصرف شما / رمز یک بار مصرف شما / رمز پویا شما / رمز پویای شما
            "رمز\\s*(?:دوم\\s*)?(?:عبور\\s*)?(?:پویا(?:ی)?|یک\\s*بار\\s*مصرف|یکبار\\s*مصرف|تراکنش)?\\s*(?:شما)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|پویا(?:ی\\s*شما|\\s+شما)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            // کد پیامکی / کد تایید شما / کد ورود / کد امنیتی ...
            "|کد\\s*(?:پیامکی|تایید|تأیید|ورود|یک\\s*بار\\s*مصرف|یکبار\\s*مصرف|احراز\\s*هویت|امنیتی|فعال\\s*سازی)\\s*(?:شما)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|کد\\s*[:：]\\s*$OTP_CODE" +
            "|کد\\s+شما\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|رمز\\s+ورود\\s*(?:شما)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|$OTP_CODE\\s+(?:کد\\s+)?(?:تایید|تأیید)\\s+شماست" +
            "|verification\\s*code\\s*(?:is)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|one[\\s\\-]?time\\s*(?:password|code|pin)\\s*(?:is)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|passcode\\s*(?:is)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|\\bcode\\s*(?:is)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|\\botp\\s*(?:is)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|\\bpin\\s*(?:code\\s*)?(?:is)?\\s*[:：\\-]?\\s*$OTP_CODE" +
            "|رمز$OTP_CODE" +
            ")"
    )
    private val TX_STRUCTURE_REGEX = Regex("(مانده|موجودی|حساب|کارت|واریز|برداشت|خرید|پرداخت|انتقال|کارمزد|ش\\s*ح|سپرده)")
    private val EXPLICIT_BANK_PHRASE_REGEX = Regex("(بانک|بلوبانک|بلو بانک|موسسه|پست بانک|پست‌بانک|blubank)")
    /**
     * Folds ZWNJ (half-space) and NBSP to a plain space for matching.
     * Banks write the same word both ways («یک‌بار» / «یک بار»,
     * «به‌پرداخت» / «به پرداخت», «پست‌بانک» / «پست بانک»); without folding,
     * every regex and keyword would need both spellings and the missed one
     * silently fails. Applied to the parse copy and to bank keywords only —
     * the fingerprint keeps the unfolded text so previously imported
     * messages still deduplicate.
     */
    internal fun foldForMatching(text: String): String =
        text.replace('\u200C', ' ').replace('\u00A0', ' ')

    private fun normalizeForMatching(raw: String): String =
        foldForMatching(PersianFormat.toLatinDigits(PersianFormat.normalizePersian(raw)))

    private val NORMALIZED_BANK_KEYWORDS: List<Pair<IranianBank, List<String>>> by lazy {
        IranianBanks.ALL.map { bank ->
            bank to bank.bodyKeywords.map { kw ->
                val trailingNl = kw.endsWith('\n')
                val trailingSpace = kw.endsWith(' ')
                val norm = normalizeForMatching(kw).lowercase()
                when {
                    trailingNl -> "$norm\n"
                    trailingSpace -> "$norm "
                    else -> norm
                }
            }
        }
    }

    /** H-01 / H-02: Shared OTP classifier used by both parser and LockedSmsSpool defense-in-depth. */
    fun isOtpMessage(bodyRaw: String): Boolean {
        if (bodyRaw.isBlank()) return false
        return OTP_REGEX.containsMatchIn(normalizeForMatching(bodyRaw))
    }

    private val BALANCE_TRAP_WORDS = Regex("(موجودی\\s+انبار|موجودی\\s+کالا|موجودی\\s+ظرفیت|باقیمانده\\s+ظرفیت|درمانده|فرمانده|بازمانده)")
    // موجودی حساب شما / مانده حساب شما / مانده فعلی / موجودی قابل برداشت / باقیمانده حساب ...
    // The label may carry a few qualifier words before the number; the number
    // itself may be signed (negative / overdrawn balance).
    private val BALANCE_LABEL_REGEX = Regex("(?:(?:موجودی|مانده|باقیمانده)(?:[ \\t]+(?:حساب|فعلی|کل|قابل[ \\t]*برداشت|نهایی|شما|بدهکار))*|م[ \\t]*:)[ \\t]*[:：]?[ \\t]*([+\\-]?[\\d,٬ \\t\\.]+)[ \\t]*(ریال|تومان|تومن|ريال|Rial|IRR)?")
    private val AMOUNT_LABEL_REGEX = Regex("(?:مبلغ|واریز|برداشت|خرید|انتقال|پرداخت|کارمزد|کسر|شارژ|دریافت)[ \\t]*[:：\\-]?[ \\t]*([+\\-]?[\\d,٬ \\t\\.]+)[ \\t]*(ریال|تومان|تومن|ريال|Rial|IRR)?")
    private val SIGNED_AMOUNT_REGEX = Regex("(?m)(?:^|[ \\t:])([+\\-])([\\d,٬]{4,})(?!\\d|:)[ \\t]*(ریال|تومان|تومن|ريال)?")
    private val TRAILING_SIGN_REGEX = Regex("(?<!\\d)([\\d,٬]{4,})([+\\-])(?!\\d|:)[ \\t]*(ریال|تومان|تومن|ريال)?")
    private val FEE_REGEX = Regex("(?:کارمزد|هزینه)[ \\t]*(?:مبلغ)?[ \\t]*[:：]?[ \\t]*([+\\-]?[\\d,٬]+)[ \\t]*[+\\-]?[ \\t]*(ریال|تومان|تومن|ريال)?")

    private val DEPOSIT_WORDS = Regex("(واریز|دریافت|افزایش|سود|حقوق|یارانه|برگشت|بازگشت|بستانکار|شارژ\\s*شد|به‌حساب|به\\s*حساب|نشست|پاداش|سهام)")
    private val WITHDRAW_WORDS = Regex("(برداشت|خرید|پرداخت|کسر|کاهش|بدهکار|کارمزد|قبض|قسط|چک\\s*پاس|انتقال\\s*از|از\\s*حساب)")
    private val FEE_ONLY_WORDS = Regex("کارمزد")

    private val FULL_DATE_REGEX = Regex("(\\d{2,4})[/\\-.](\\d{1,2})[/\\-.](\\d{1,2})")
    private val SHORT_DATE_REGEX = Regex("\\b(0?[1-9]|1[0-2])/([0-2]?[0-9]|3[01])\\b")
    private val STAMP_DASH_TIME_REGEX = Regex("\\b\\d{3,4}-\\d{1,2}:\\d{2}(?::\\d{2})?\\b")
    // Refah: "5/09/01-20:07" (only the last digit of the year).
    private val ONE_DIGIT_YEAR_STAMP_REGEX = Regex("(?<![\\d/])(\\d)/(\\d{1,2})/(\\d{1,2})(?=[ \\t]*-[ \\t]*\\d{1,2}:\\d{2})")
    // Melli: "0927-01:35" (month and day glued together, no year).
    private val GLUED_MONTH_DAY_STAMP_REGEX = Regex("(?<![\\d,/])(0?[1-9]|1[0-2])([0-2]\\d|3[01])(?=-\\d{1,2}:\\d{2})")
    // Sepah "8/26-18:46", Refah "08/06-21:45": month/day then time. Without this the generic
    // reader takes "08/06-21" as year/month/day.
    private val MONTH_DAY_STAMP_REGEX = Regex("(?<![\\d/])(0?[1-9]|1[0-2])/([0-3]?\\d)(?=[ \\t]*-[ \\t]*\\d{1,2}:\\d{2})")
    private val TIME_REGEX = Regex("(\\d{1,2}):(\\d{2})(?::(\\d{2}))?")
    private val CARD_NUMBER_REGEX = Regex("\\b(\\d{6})[\\d\\*\\-\\s]{4,10}(\\d{4})\\b")
    private val ACCOUNT_TAIL_REGEX = Regex("(?:حساب|کارت|شماره|ش\\s*ح|سپرده)\\s*[:：\\-\\.]?\\s*[\\d\\*\\-\\.]+?(\\d{4})\\b")
    private val MERCHANT_REGEX = Regex("(?<![\\u0600-\\u06FF])(?:پذیرنده|فروشگاه|در|به[ \\t\\u00A0]+نام|مرکز)(?![\\u0600-\\u06FF])[ \\t\\u00A0]*[:：\\-]?[ \\t\\u00A0]*([\\u0600-\\u06FFa-zA-Z0-9 \\t\\u00A0\\.\\-_]{2,36})")

    private val OTP_PURCHASE_MERCHANT_REGEX = Regex("(?m)^[ \\t]*خرید[ \\t\\r]*\\n[ \\t]*([^\\n:]{2,40}?)[ \\t\\r]*$")

    fun parse(
        senderRaw: String,
        bodyRaw: String,
        arrivalAtMillis: Long
    ): SmsParseOutcome = runCatching {
        parseInternal(senderRaw, bodyRaw, arrivalAtMillis)
    }.getOrElse {
        SmsParseOutcome.Ignored
    }

    private fun parseInternal(
        senderRaw: String,
        bodyRaw: String,
        arrivalAtMillis: Long
    ): SmsParseOutcome {
        // Unfolded copy feeds the fingerprint (stable vs older imports);
        // the folded copy (ZWNJ/NBSP -> space) feeds every matcher.
        val bodyUnfolded = PersianFormat.toLatinDigits(PersianFormat.normalizePersian(bodyRaw))
        val bodyNorm = foldForMatching(bodyUnfolded)
        val senderNorm = PersianFormat.toLatinDigits(PersianFormat.normalizePersian(senderRaw)).trim()

        if (bodyNorm.isBlank()) return SmsParseOutcome.Ignored

        // 0. H-03: Personal mobile phone numbers are never auto-parsed or stored.
        // Sole exception: an exact known bank sender that is mobile-shaped
        // (Blu sends from +98 9999987641) whose body carries that bank's own
        // header. It is only parsed; SenderApprovalEngine still requires the
        // user's explicit approval for it, never auto-approval.
        if (PersianFormat.isPersonalMobileNumber(senderNorm)) {
            val exactBank = IranianBanks.findByExactSender(senderNorm)
            val head = bodyNorm.take(45).lowercase()
            val headerMatches = exactBank != null && exactBank.bodyKeywords.any {
                head.contains(normalizeForMatching(it).lowercase())
            }
            if (!headerMatches) return SmsParseOutcome.Ignored
        }

        // 0b. Bank login / welcome notices carry no money and must not reach the review queue.
        if (LOGIN_NOTICE_REGEX.containsMatchIn(bodyNorm) && !MONEY_EVIDENCE_REGEX.containsMatchIn(bodyNorm)) {
            return SmsParseOutcome.Ignored
        }

        // 1. Handle OTP purchase messages strictly without storing the OTP code
        if (OTP_REGEX.containsMatchIn(bodyNorm)) {
            val merchant = OTP_PURCHASE_MERCHANT_REGEX.find(bodyNorm)?.groupValues?.get(1)
                ?.let { sanitizeMerchant(it) }
                ?: extractMerchant(bodyNorm)
            val amount = extractLabeledAmount(bodyNorm)
            return if (!merchant.isNullOrBlank()) {
                SmsParseOutcome.MerchantHintOnly(
                    OtpMerchantHint(
                        merchantName = merchant,
                        amountRial = amount,
                        createdAtMillis = arrivalAtMillis
                    )
                )
            } else {
                SmsParseOutcome.Ignored
            }
        }

        // 2. Ignore promotions with links / non-transaction advertising SMS
        val hasStrongBankSignal = IranianBanks.findByExactSender(senderNorm) != null ||
            bodyNorm.contains("موجودی") || bodyNorm.contains("مانده")
        if (PROMO_LINK_REGEX.containsMatchIn(bodyNorm) &&
            !(bodyNorm.contains("مانده") && Regex("\\d{4,}").containsMatchIn(bodyNorm))
        ) {
            return SmsParseOutcome.Ignored
        }

        // 3. Identify bank (sender takes STRICT priority so destination bank name in body cannot steal it!)
        val bankId = identifyBankId(senderNorm, bodyNorm)

        // 4. Ignore pure service messages (welcome, login, card delivery)
        if (SERVICE_ONLY_REGEX.containsMatchIn(bodyNorm) &&
            !DEPOSIT_WORDS.containsMatchIn(bodyNorm) &&
            !WITHDRAW_WORDS.containsMatchIn(bodyNorm)
        ) {
            return SmsParseOutcome.Ignored
        }

        // 5. Reject personal / non-bank SMS completely
        val isBankLike = bankId != null ||
            (hasStrongBankSignal && (bodyNorm.contains("ریال") || bodyNorm.contains("تومان") || bodyNorm.contains("تومن")))
        if (!isBankLike) return SmsParseOutcome.Ignored

        // 6. Clean promotional trap words containing "موجودی"/"مانده" and strip dates/times before numeric extraction
        val cleanedForAmounts = bodyNorm
            .replace(STAMP_DASH_TIME_REGEX, " ")
            .replace(FULL_DATE_REGEX, " ")
            .replace(TIME_REGEX, " ")
            .replace(SHORT_DATE_REGEX, " ")
        // One cleaned text for balance, fee, amount and direction so match
        // ranges line up: a signed fee or signed balance must never be
        // mistaken for the signed transaction amount.
        val cleaned = cleanedForAmounts.replace(BALANCE_TRAP_WORDS, " ")

        // 7. Extract card/account tail (last 4 digits only)
        val maskedTail = extractMaskedTail(bodyNorm)

        // 8. Extract latest valid resulting balance (skip card numbers after label)
        val balance = extractLatestBalance(cleaned)
        val balanceRial = balance?.valueRial
        val fee = extractFee(cleaned)
        val feeRial = fee?.valueRial ?: 0L
        val excludedRanges = listOfNotNull(balance?.range, fee?.range) +
            BALANCE_LABEL_REGEX.findAll(cleaned).map { it.range }.toList()

        // 9. Extract direction (handle both-sides transfer + fee-only withdrawal + signed amounts)
        val direction = determineDirection(cleaned, excludedRanges)

        // 10. Extract exact transaction amount in Rial (avoid small counts like "3 روز" or date fragments)
        var amountRial = extractTransactionAmountRial(cleaned, excludedRanges)
        if (amountRial == null && FEE_ONLY_WORDS.containsMatchIn(bodyNorm) && feeRial > 0L) {
            amountRial = feeRial
        }

        // If bank-like but missing amount or direction, put into Review Queue (never drop, never guess)
        if (amountRial == null || amountRial <= 0L || direction == null) {
            return SmsParseOutcome.NeedsReview(
                ReviewCandidate(
                    senderAddress = senderNorm,
                    bankIdHint = bankId,
                    extractedAmountRial = amountRial,
                    extractedBalanceRial = balanceRial,
                    extractedTail = maskedTail,
                    reasonFa = when {
                        amountRial == null -> "مبلغ تراکنش با اطمینان تشخیص داده نشد"
                        direction == null -> "نوع تراکنش (واریز یا برداشت) مشخص نبود"
                        else -> "نیاز به بررسی دستی دارد"
                    },
                    receivedAtMillis = arrivalAtMillis
                )
            )
        }

        val finalBankId = bankId ?: IranianBanks.UNKNOWN.id
        val occurredAt = extractOccurredAtMillis(bodyNorm, arrivalAtMillis)
        val isFeeOnly = FEE_ONLY_WORDS.containsMatchIn(bodyNorm) &&
            !DEPOSIT_WORDS.containsMatchIn(bodyNorm) &&
            !bodyNorm.contains("خرید") && !bodyNorm.contains("انتقال") && !bodyNorm.contains("قبض")
        val (txType, channel) = classifyTypeAndChannel(bodyNorm, direction, feeRial == amountRial || isFeeOnly)
        val merchant = extractMerchant(bodyNorm).orEmpty()

        // Stable unique fingerprint: sender + normalized text + rounded day/time + resulting balance
        // The day key deliberately keeps the older date reading, so messages imported before
        // the date fixes still hash to the same fingerprint and are not inserted twice.
        val dayKey = JalaliCalendar.fromEpochMillis(
            extractJalaliDateTimeMillis(bodyNorm, arrivalAtMillis, legacyFingerprintReading = true)
        ).dayKey()
        val fingerprintBody = bodyUnfolded
            .replace('\u066C', ',')
            .replace('\u060C', ',')
            .replace(Regex("\\s+"), " ")
        val fingerprint = CryptoEngine.sha256Hex(
            "$senderNorm|$fingerprintBody|$dayKey|${balanceRial ?: "NB"}"
        )

        return SmsParseOutcome.Transaction(
            ParsedBankTransaction(
                bankId = finalBankId,
                direction = direction,
                amountRial = amountRial,
                resultingBalanceRial = balanceRial,
                feeRial = feeRial,
                maskedTail = maskedTail,
                occurredAtMillis = occurredAt,
                arrivalAtMillis = arrivalAtMillis,
                txType = txType,
                channel = channel,
                merchantOrCounterparty = merchant,
                fingerprint = fingerprint
            )
        )
    }

    private fun identifyBankId(sender: String, body: String): String? {
        // Priority 1: Exact sender match (prevents destination bank in transfer text from stealing identity)
        IranianBanks.findByExactSender(sender)?.let { return it.id }

        val hasTxStructure = TX_STRUCTURE_REGEX.containsMatchIn(body)

        // Priority 2: Bank header at the start of message body (first 45 chars).
        // Bare words (e.g., "سامان", "مسکن", "ملت") only match when they appear as a standalone
        // header line or explicit bank/institution phrase, never inside conversational prose.
        if (hasTxStructure) {
            val head = body.take(45).lowercase()
            val firstLine = body.lineSequence().firstOrNull().orEmpty().trim('*', ' ', '\t').lowercase()
            NORMALIZED_BANK_KEYWORDS.firstOrNull { (_, keywords) ->
                keywords.any { kw ->
                    val kwTrim = kw.trim()
                    val isExplicitHeader = kwTrim.contains("بانک") || kwTrim.contains("موسسه") ||
                        kwTrim.contains("بلو") || kwTrim.contains("blu") ||
                        kwTrim.contains("پست") || kwTrim.contains("دیما") ||
                        kwTrim.contains("dima") || kwTrim.contains("ویپاد") ||
                        kwTrim.contains("بام") || kwTrim.contains("صاپ") ||
                        kwTrim.contains("بهپرداخت") || kwTrim.contains("به‌پرداخت")
                    if (isExplicitHeader) {
                        head.contains(kw)
                    } else {
                        firstLine == kwTrim || firstLine.startsWith("بانک $kwTrim") || firstLine.startsWith("موسسه $kwTrim")
                    }
                }
            }?.let { return it.first.id }
        }

        // Priority 3: Card BIN prefix in message. Shared BINs (621986
        // Saman/Blu, 610433 Mellat/Dima) are never guessed: exactly one
        // candidate must be corroborated by an explicit bank phrase in the
        // body (destination mentions stripped), otherwise the bank stays
        // unknown and the sender goes through manual approval.
        CARD_NUMBER_REGEX.find(body)?.let { match ->
            val candidates = IranianBanks.findAllByBin(match.groupValues[1])
            if (candidates.size == 1) return candidates.single().id
            if (candidates.size > 1) {
                val strippedDestination = body
                    .replace(Regex("(به|مقصد|گیرنده)\\s+بانک\\s+[\\u0600-\\u06FF]+"), " ")
                    .lowercase()
                val corroborated = candidates.filter { bank ->
                    bank.bodyKeywords.any { kw ->
                        val norm = normalizeForMatching(kw).lowercase().trim()
                        val explicit = norm.contains("بانک") || norm.contains("دیما") ||
                            norm.contains("بلو") || norm.contains("dima") || norm.contains("blu")
                        explicit && strippedDestination.contains(norm)
                    }
                }
                if (corroborated.size == 1) return corroborated.single().id
            }
        }

        // Priority 4: Legacy Bank Mellat signature wording (no bank name, compact "مانده:" / "حساب:" / "برداشت")
        if (Regex("حساب\\s*[:]?[\\s\\*]*\\d{4,}").containsMatchIn(body) &&
            Regex("مانده\\s*[:]?\\s*[\\d,٬]").containsMatchIn(body) &&
            Regex("\\d{2}/\\d{2}(?:/\\d{2})?\\s*-?\\s*\\d{2}:\\d{2}").containsMatchIn(body)
        ) {
            return "mellat"
        }

        // Priority 5 (H-03): Explicit bank/institution header phrase (NOT bare words like "سامان"/"مسکن"/"ملت"
        // and NOT destination bank mentions) combined with real bank transaction structure.
        if (hasTxStructure && EXPLICIT_BANK_PHRASE_REGEX.containsMatchIn(body)) {
            val strippedDestination = body.replace(Regex("(به|مقصد|گیرنده)\\s+بانک\\s+[\\u0600-\\u06FF]+"), " ")
            val lower = strippedDestination.lowercase()
            NORMALIZED_BANK_KEYWORDS.firstOrNull { (_, keywords) ->
                keywords.any { kw ->
                    (kw.contains("بانک") || kw.contains("موسسه") || kw.contains("بلو") || kw.contains("blu")) &&
                        lower.contains(kw)
                }
            }?.let { return it.first.id }
        }

        return null
    }

    private fun extractMaskedTail(body: String): String? {
        CARD_NUMBER_REGEX.find(body)?.let { return it.groupValues[2] }
        ACCOUNT_TAIL_REGEX.find(body)?.let { return it.groupValues[1] }
        Regex("\\*{2,}(\\d{4})").find(body)?.let { return it.groupValues[1] }
        return null
    }

    /** A parsed money value plus where it was found, so other extractors can avoid it. */
    private data class MoneyMatch(val valueRial: Long, val range: IntRange)

    private fun IntRange.overlaps(other: IntRange): Boolean =
        first <= other.last && other.first <= last

    private fun extractLatestBalance(text: String): MoneyMatch? {
        var latest: MoneyMatch? = null
        for (m in BALANCE_LABEL_REGEX.findAll(text)) {
            val rawNum = m.groupValues[1].trim()
            val digitsOnly = rawNum.replace(Regex("[^\\d]"), "")
            // Trap guard: a bare 15-16 digit run after "موجودی" is a card
            // number, NEVER a balance. A grouped amount (commas) or one
            // carrying a currency unit is money however large.
            val looksLikeCardNumber = digitsOnly.length >= 15 &&
                !rawNum.contains(',') && !rawNum.contains('٬') &&
                m.groupValues[2].isBlank()
            if (looksLikeCardNumber) continue
            // Trap guard: tiny 1-2 digit count is never a balance unless explicitly zero
            if (digitsOnly.length in 1..2 && digitsOnly != "0") continue
            val parsed = parseAmountToRial(rawNum, m.groupValues[2], defaultUnitIsRial = true)
                ?: continue
            // Negative balance: a minus sign that is really a sign, not the
            // glued label separator in "مانده-900,000". A sign is separated
            // from the label by a colon/space ("مانده: -100,000"), written
            // after the number ("مانده: 100,000- ریال"), or the label says
            // بدهکار. A dash glued to the label word is just a separator.
            val numberStart = m.groups[1]?.range?.first ?: m.range.first
            val charBeforeNumber = text.getOrNull(numberStart - 1)
            val leadingMinusIsSign = rawNum.startsWith("-") &&
                (charBeforeNumber == ' ' || charBeforeNumber == '\t' ||
                    charBeforeNumber == ':' || charBeforeNumber == '：')
            val afterMatch = text.getOrNull(m.range.last + 1)
            val afterThat = text.getOrNull(m.range.last + 2)
            val trailingMinusIsSign = afterMatch == '-' &&
                (afterThat == null || (!afterThat.isDigit() && afterThat != ':'))
            val negative = leadingMinusIsSign || trailingMinusIsSign ||
                m.value.contains("بدهکار")
            latest = MoneyMatch(
                valueRial = if (negative) -kotlin.math.abs(parsed) else parsed,
                range = m.range
            ) // Latest balance wins!
        }
        return latest
    }

    private fun extractFee(text: String): MoneyMatch? {
        val m = FEE_REGEX.find(text) ?: return null
        val value = parseAmountToRial(m.groupValues[1], m.groupValues[2], true) ?: return null
        return MoneyMatch(value, m.range)
    }

    private fun extractLabeledAmount(text: String): Long? {
        // In an OTP message the first labeled amount is the purchase amount;
        // a fee label must not stand in for it.
        val matches = AMOUNT_LABEL_REGEX.findAll(text).toList()
        val chosen = matches.firstOrNull { !it.value.contains("کارمزد") } ?: matches.firstOrNull()
            ?: return null
        return parseAmountToRial(chosen.groupValues[1], chosen.groupValues[2], true)
    }

    /**
     * The signed transaction amount, if the message writes one. Candidates
     * overlapping the balance or fee match are excluded: a signed fee
     * ("کارمزد: -5,000") or a negative balance ("مانده: -100,000") must
     * never hijack the amount or flip the direction.
     */
    private fun findSignedAmount(text: String, excludedRanges: List<IntRange>): MoneyMatch? {
        // Sign written after the number (e.g. "150,000-", Melli/Refah "14,015,371+")
        for (m in TRAILING_SIGN_REGEX.findAll(text)) {
            if (excludedRanges.any { m.range.overlaps(it) }) continue
            val v = parseAmountToRial(m.groupValues[1], m.groupValues[3], true) ?: continue
            if (v >= 100L) return MoneyMatch(
                if (m.groupValues[2] == "+") v else -v, m.range
            )
        }
        // Explicit signed amount (+500,000 or -250,000)
        for (m in SIGNED_AMOUNT_REGEX.findAll(text)) {
            if (excludedRanges.any { m.range.overlaps(it) }) continue
            val v = parseAmountToRial(m.groupValues[2], m.groupValues[3], true) ?: continue
            if (v >= 100L) return MoneyMatch(
                if (m.groupValues[1] == "+") v else -v, m.range
            )
        }
        return null
    }

    private fun extractTransactionAmountRial(text: String, excludedRanges: List<IntRange>): Long? {
        // 1. Signed amount (fee/balance ranges excluded). An amount equal to
        // the resulting balance is legitimate (deposit into an empty
        // account) and is no longer dropped.
        findSignedAmount(text, excludedRanges)?.let { return kotlin.math.abs(it.valueRial) }

        // 2. Labeled amount phrases (fee label only as a last resort)
        val labeled = AMOUNT_LABEL_REGEX.findAll(text).mapNotNull { m ->
            if (excludedRanges.any { m.range.overlaps(it) } && !m.value.contains("کارمزد")) {
                return@mapNotNull null
            }
            val v = parseAmountToRial(m.groupValues[1], m.groupValues[2], true)
            val isFeeLabel = m.value.contains("کارمزد")
            if (v != null && v >= 100L) v to isFeeLabel else null
        }.toList()
        labeled.firstOrNull { !it.second }?.let { return it.first }
        labeled.firstOrNull()?.let { return it.first }

        // 3. Label with intervening words: "خرید پایانه فروش: 1,234" / "خرید اینترنتی: 1,234"
        Regex("(?:خرید|برداشت|واریز|پرداخت|انتقال|مبلغ)(?:[ \\t]+[\\u0600-\\u06FF]+){1,3}[ \\t]*[:：\\-][ \\t]*([+\\-]?[\\d,٬]+)[ \\t]*(ریال|تومان|تومن|ريال)?")
            .findAll(text).forEach { m ->
                if (excludedRanges.any { m.range.overlaps(it) }) return@forEach
                val v = parseAmountToRial(m.groupValues[1], m.groupValues[2], true)
                if (v != null && v >= 100L) return v
            }

        // 4. Sentence form (Blu): "<amount> ریال از حساب شما پرید" / "<amount> ریال به حساب شما نشست"
        // Any currency amount outside the balance/fee matches — including
        // one equal to the balance (first deposit into an empty account).
        for (m in Regex("([\\d,٬]{4,})[ \\t]*(ریال|تومان|تومن|ريال)").findAll(text)) {
            if (excludedRanges.any { m.range.overlaps(it) }) continue
            val before = text.substring(maxOf(0, m.range.first - 16), m.range.first)
            if (before.contains("موجودی") || before.contains("مانده")) continue
            val v = parseAmountToRial(m.groupValues[1], m.groupValues[2], true)
            if (v != null && v >= 100L) return v
        }

        // 5. Compact glued format: e.g. "برداشت250000ریال" or "واریز1200000"
        Regex("(واریز|برداشت|خرید|پرداخت|انتقال|مبلغ)(\\d{3,13})(ریال|تومان|تومن|ريال)?")
            .findAll(text).forEach { m ->
                if (excludedRanges.any { m.range.overlaps(it) }) return@forEach
                val v = parseAmountToRial(m.groupValues[2], m.groupValues[3], true)
                if (v != null && v >= 100L) return v
            }

        return null
    }

    private fun determineDirection(text: String, excludedRanges: List<IntRange>): TxDirection? {
        // Explicit signed amount first (signed fee/balance excluded)
        findSignedAmount(text, excludedRanges)?.let {
            return if (it.valueRial > 0) TxDirection.IN else TxDirection.OUT
        }

        // Both-sides transfer trap: direction follows the phrase referencing user's account ("از حساب شما" vs "به حساب شما")
        if (text.contains("از حساب") && text.contains("به حساب")) {
            val fromIdx = text.indexOf("از حساب")
            val toIdx = text.indexOf("به حساب")
            if (text.contains("به حساب شما") || text.contains("واریز به حساب")) return TxDirection.IN
            if (text.contains("از حساب شما") || text.contains("برداشت از حساب")) return TxDirection.OUT
            return if (fromIdx < toIdx) TxDirection.OUT else TxDirection.IN
        }

        // Fee-only message is always a withdrawal
        if (FEE_ONLY_WORDS.containsMatchIn(text) && !DEPOSIT_WORDS.containsMatchIn(text)) {
            return TxDirection.OUT
        }

        val hasIn = DEPOSIT_WORDS.containsMatchIn(text)
        val hasOut = WITHDRAW_WORDS.containsMatchIn(text)
        return when {
            hasIn && !hasOut -> TxDirection.IN
            hasOut && !hasIn -> TxDirection.OUT
            hasIn && hasOut -> {
                // First action keyword typically states the transaction direction
                val inIdx = DEPOSIT_WORDS.find(text)?.range?.first ?: Int.MAX_VALUE
                val outIdx = WITHDRAW_WORDS.find(text)?.range?.first ?: Int.MAX_VALUE
                if (inIdx < outIdx) TxDirection.IN else TxDirection.OUT
            }
            else -> null
        }
    }

    /**
     * Exact money parsing — integer arithmetic only, never Double, so large
     * Rial values keep every digit. Returns the absolute value; sign is the
     * caller's business (direction / negative balance). Decimal forms
     * ("1250.50" Toman = 12,505 Rial) are scaled exactly; a sub-Rial
     * remainder truncates toward zero. Dot-grouped thousands ("1.250.000")
     * are not decimals. Overflow or absurd digit counts return null.
     */
    private fun parseAmountToRial(rawNumber: String, unitRaw: String, defaultUnitIsRial: Boolean): Long? {
        val cleaned = rawNumber.trim()
            .removePrefix("+")
            .removePrefix("-")
            .replace(" ", "")
            .replace("\t", "")
            .replace("٬", "")
            .replace(",", "")
        if (cleaned.isEmpty() || cleaned.any { !it.isDigit() && it != '.' }) return null

        val isToman = unitRaw.contains("تومان") || unitRaw.contains("تومن") ||
            (!defaultUnitIsRial && unitRaw.isBlank())
        val unitMultiplier = if (isToman) 10L else 1L

        val lastDot = cleaned.lastIndexOf('.')
        val fractionDigits = if (lastDot >= 0) cleaned.length - lastDot - 1 else 0
        val isDecimal = lastDot > 0 && fractionDigits in 1..2 &&
            cleaned.substring(0, lastDot).replace(".", "").isNotEmpty()
        return try {
            if (isDecimal) {
                val intPart = cleaned.substring(0, lastDot).replace(".", "")
                val fracPart = cleaned.substring(lastDot + 1)
                if (intPart.length > 15) return null
                val scaled = Math.addExact(
                    Math.multiplyExact(intPart.toLong(), if (fractionDigits == 1) 10L else 100L),
                    fracPart.toLong()
                )
                // scaled is value * 10^fractionDigits in the written unit.
                Math.multiplyExact(scaled, unitMultiplier) /
                    (if (fractionDigits == 1) 10L else 100L)
            } else {
                val digits = cleaned.replace(".", "")
                if (digits.length > 16) return null
                Math.multiplyExact(digits.toLong(), unitMultiplier)
            }
        } catch (e: ArithmeticException) {
            null
        } catch (e: NumberFormatException) {
            null
        }
    }

    /** Bank-specific stamps first, then the generic date/time reader. */
    private fun extractOccurredAtMillis(text: String, fallbackMillis: Long): Long {
        val base = extractJalaliDateTimeMillis(text, fallbackMillis)
        val cal = Calendar.getInstance(JalaliCalendar.TEHRAN_TZ).apply { timeInMillis = base }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val arrivalYear = JalaliCalendar.fromEpochMillis(fallbackMillis).year

        fun build(year: Int, month: Int, day: Int): Long? =
            if (month in 1..12 && day in 1..JalaliCalendar.monthLength(year, month)) {
                JalaliCalendar.toEpochMillis(JalaliDate(year, month, day), hour, minute, 0)
            } else null

        ONE_DIGIT_YEAR_STAMP_REGEX.find(text)?.let { m ->
            val (digit, month, day) = m.destructured
            var year = arrivalYear - arrivalYear % 10 + digit.toInt()
            if (year > arrivalYear) year -= 10
            build(year, month.toInt(), day.toInt())?.let { return it }
        }

        (MONTH_DAY_STAMP_REGEX.find(text) ?: GLUED_MONTH_DAY_STAMP_REGEX.find(text))?.let { m ->
            val (month, day) = m.destructured
            val thisYear = build(arrivalYear, month.toInt(), day.toInt())
            // A stamp later than the arrival belongs to last year (Esfand SMS read in Farvardin).
            if (thisYear != null && thisYear <= fallbackMillis + 24L * 3_600_000L) return thisYear
            build(arrivalYear - 1, month.toInt(), day.toInt())?.let { return it }
        }
        // Sanity cap: a transaction cannot be stamped more than a day after
        // it arrived (clock skew allowance). Far-future readings — a
        // Gregorian year read as Jalali, a promo expiry date — fall back to
        // the arrival time instead of poisoning reports and balances.
        return if (base <= fallbackMillis + 24L * 3_600_000L) base else fallbackMillis
    }

    /**
     * [legacyFingerprintReading] reproduces the pre-fix date reading exactly
     * (Gregorian year taken as Jalali, no sanity bounds) and is used ONLY
     * for the fingerprint day key, so messages imported by older versions
     * still deduplicate. The occurred-at reading converts Gregorian dates
     * and rejects implausible years.
     */
    private fun extractJalaliDateTimeMillis(
        text: String,
        fallbackMillis: Long,
        legacyFingerprintReading: Boolean = false
    ): Long {
        val fallbackJalali = JalaliCalendar.fromEpochMillis(fallbackMillis)
        val cal = Calendar.getInstance(JalaliCalendar.TEHRAN_TZ).apply { timeInMillis = fallbackMillis }
        var hour = cal.get(Calendar.HOUR_OF_DAY)
        var minute = cal.get(Calendar.MINUTE)
        var second = 0

        TIME_REGEX.find(text)?.let { tm ->
            val h = tm.groupValues[1].toIntOrNull()
            val m = tm.groupValues[2].toIntOrNull()
            val s = tm.groupValues[3].toIntOrNull() ?: 0
            if (h != null && m != null && h in 0..23 && m in 0..59) {
                hour = h; minute = m; second = s.coerceIn(0, 59)
            }
        }

        FULL_DATE_REGEX.find(text)?.let { dm ->
            val p1 = dm.groupValues[1].toIntOrNull() ?: return@let
            val p2 = dm.groupValues[2].toIntOrNull() ?: return@let
            val p3 = dm.groupValues[3].toIntOrNull() ?: return@let
            if (legacyFingerprintReading) {
                val year = when {
                    p1 >= 1300 -> p1
                    p1 in 0..99 -> 1400 + p1
                    else -> fallbackJalali.year
                }
                if (p2 in 1..12 && p3 in 1..JalaliCalendar.monthLength(year, p2)) {
                    return JalaliCalendar.toEpochMillis(JalaliDate(year, p2, p3), hour, minute, second)
                }
                return@let
            }
            when {
                // Gregorian stamp (2025/12/29): convert, never read as Jalali 2025.
                p1 in 1900..2100 -> {
                    val gregorianDay = gregorianMonthLength(p1, p2)
                    if (gregorianDay != null && p3 in 1..gregorianDay) {
                        val jalali = JalaliCalendar.gregorianToJalali(p1, p2, p3)
                        return JalaliCalendar.toEpochMillis(jalali, hour, minute, second)
                    }
                }
                // Full Jalali year, within a plausible SMS era.
                p1 in 1350..(fallbackJalali.year + 1) -> {
                    if (p2 in 1..12 && p3 in 1..JalaliCalendar.monthLength(p1, p2)) {
                        return JalaliCalendar.toEpochMillis(JalaliDate(p1, p2, p3), hour, minute, second)
                    }
                }
                // Two-digit Jalali year (05/09/29 = 1405).
                p1 in 0..99 -> {
                    val year = 1400 + p1
                    if (p2 in 1..12 && p3 in 1..JalaliCalendar.monthLength(year, p2)) {
                        return JalaliCalendar.toEpochMillis(JalaliDate(year, p2, p3), hour, minute, second)
                    }
                }
                // Anything else (1500-1899, >2100, 3-digit) is not a date
                // this app will trust; fall through to arrival-based reading.
                else -> Unit
            }
        }

        // Year-less stamp: e.g., 03/15 or 12/29
        SHORT_DATE_REGEX.find(text)?.let { ym ->
            val m = ym.groupValues[1].toIntOrNull() ?: return@let
            val d = ym.groupValues[2].toIntOrNull() ?: return@let
            var year = fallbackJalali.year
            if (d in 1..JalaliCalendar.monthLength(year, m)) {
                val candidate = JalaliCalendar.toEpochMillis(JalaliDate(year, m, d), hour, minute, second)
                if (candidate > fallbackMillis + 24L * 3_600_000L) {
                    year -= 1
                    if (d in 1..JalaliCalendar.monthLength(year, m)) {
                        return JalaliCalendar.toEpochMillis(JalaliDate(year, m, d), hour, minute, second)
                    }
                }
                return candidate
            }
        }
        return JalaliCalendar.toEpochMillis(fallbackJalali, hour, minute, second)
    }

    private fun classifyTypeAndChannel(body: String, direction: TxDirection, isFeeOnly: Boolean): Pair<String, String> =
        when {
            isFeeOnly -> "FEE" to "بانک"
            body.contains("حقوق") -> "SALARY" to "واریز سازمانی"
            body.contains("یارانه") || body.contains("سهام عدالت") -> "DIVIDEND" to "دولتی"
            body.contains("سود") -> "PROFIT" to "بانک"
            body.contains("خرید اینترنتی") || body.contains("اینترنتی") || body.contains("درگاه") -> "INTERNET" to "اینترنت"
            body.contains("پوز") || body.contains("pos") || body.contains("پایانه") || body.contains("خرید") -> "POS" to "کارتخوان"
            body.contains("کارت به کارت") || body.contains("شتاب") -> "SHETAB" to "شتاب"
            body.contains("پایا") -> "TRANSFER" to "پایا"
            body.contains("ساتنا") -> "TRANSFER" to "ساتنا"
            body.contains("پل") -> "TRANSFER" to "پل"
            body.contains("قبض") -> "BILL" to "قبض"
            body.contains("قسط") -> "INSTALLMENT" to "اقساط"
            direction == TxDirection.IN -> "TRANSFER" to "واریز"
            else -> "OTHER" to "نامشخص"
        }

    private fun gregorianMonthLength(year: Int, month: Int): Int? = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) 29 else 28
        else -> null
    }

    /**
     * Merchant digit guard: a merchant name never carries a long digit run.
     * Anything from the first 4+ digit run (or grouped code) onward is cut,
     * so an OTP code, terminal id, amount or card tail can never be stored
     * as a "merchant". Short digits in real names (فروشگاه ۲۴) survive.
     */
    internal fun sanitizeMerchant(raw: String): String? {
        var cleaned = raw
            .replace(Regex("(برداشت|واریز|خرید|مبلغ|مانده|موجودی|تاریخ|ساعت|رمز|ریال|تومان|تومن|ريال).*"), "")
        val digitRun = Regex("\\d{4,}|\\d{3}[ \\-]\\d{3}").find(cleaned)
        if (digitRun != null) cleaned = cleaned.substring(0, digitRun.range.first)
        cleaned = cleaned.trim().trim('-', ':', '：', '.', ' ')
        if (cleaned.length < 2) return null
        // Paranoia: no surviving digit sequence may look like a code.
        if (Regex("\\d{4,}").containsMatchIn(cleaned)) return null
        if (cleaned.count { it.isDigit() } >= 6) return null
        return cleaned
    }

    private fun extractMerchant(body: String): String? {
        val m = MERCHANT_REGEX.find(body) ?: return null
        return sanitizeMerchant(m.groupValues[1])
    }
}
