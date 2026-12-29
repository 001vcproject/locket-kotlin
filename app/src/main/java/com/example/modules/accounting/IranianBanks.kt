package com.example.modules.accounting

import androidx.compose.ui.graphics.Color
import com.example.core.util.PersianFormat

/** Offline brand identity for Iranian banks and credit institutions (31+ incl. Blu & Dima). */
data class IranianBank(
    val id: String,
    val nameFa: String,
    val shortNameFa: String,
    val brandColorHex: Long,
    val senders: List<String>,
    val bodyKeywords: List<String>,
    val bins: List<String>
) {
    val color: Color get() = Color(brandColorHex)
}

object IranianBanks {
    val ALL: List<IranianBank> = listOf(
        IranianBank("mellat", "بانک ملت", "ملت", 0xFFDC2626,
            senders = listOf("MELLAT", "BANKMELLAT", "BANK MELLAT", "BPMELLAT", "98200033", "200033", "1000200033", "300033033"),
            bodyKeywords = listOf("بانک ملت", "ملت", "بهپرداخت ملت", "به‌پرداخت"),
            bins = listOf("610433", "991975")),
        IranianBank("dima", "بانک دیجیتال دیما (ملت)", "دیما", 0xFFE11D48,
            senders = listOf("DIMA", "DIMABANK", "MELLATDIMA"),
            bodyKeywords = listOf("دیما", "dima"),
            bins = listOf("610433")),
        IranianBank("blu", "بلوبانک (سامان)", "بلو", 0xFF0EA5E9,
            // Blu's real SMS sender is a mobile-shaped number (+98 9999987641);
            // it must be listed exactly or the personal-number guard drops it.
            senders = listOf("BLU", "BLUBANK", "BLU BANK", "98200001100", "200001100",
                "+989999987641", "989999987641", "09999987641", "9999987641"),
            bodyKeywords = listOf("بلوبانک", "بلو بانک", "blubank", "blu", "بلو\n", "بلو "),
            bins = listOf("621986")),
        IranianBank("melli", "بانک ملی ایران", "ملی", 0xFF1D4ED8,
            senders = listOf("BMI", "MELLI", "BANKMELLI", "BANK MELLI", "9820003", "20003", "100003000"),
            bodyKeywords = listOf("بانک ملی", "ملی ایران", "بام"),
            bins = listOf("603799", "170019")),
        IranianBank("sepah", "بانک سپه", "سپه", 0xFF0369A1,
            // Legacy brands Ansar, Ghavamin, Hekmat, Mehr Eqtesad, Kosar intentionally map to Sepah
            senders = listOf("SEPAH", "BANKSEPAH", "ANSAR", "GHAVAMIN", "HEKMAT", "MEHREQTESAD", "KOSAR", "98100020003000", "30002000"),
            bodyKeywords = listOf("بانک سپه", "سپه", "انصار", "قوامین", "حکمت", "مهر اقتصاد", "کوثر"),
            bins = listOf("589210", "627381", "639599", "636949", "639370", "505801")),
        IranianBank("saderat", "بانک صادرات ایران", "صادرات", 0xFF1E40AF,
            senders = listOf("BSI", "SADERAT", "BANKSADERAT", "SEPEHR", "98200000060", "200000060"),
            bodyKeywords = listOf("بانک صادرات", "صادرات", "صاپ"),
            bins = listOf("603769")),
        IranianBank("tejarat", "بانک تجارت", "تجارت", 0xFF2563EB,
            senders = listOf("TEJARAT", "BANKTEJARAT", "TEJARATBANK", "98200000070", "300000070"),
            bodyKeywords = listOf("بانک تجارت", "تجارت"),
            bins = listOf("627353", "585983")),
        IranianBank("keshavarzi", "بانک کشاورزی", "کشاورزی", 0xFF15803D,
            senders = listOf("BKI", "KESHAVARZI", "BANKKESHAVARZI", "9810000909"),
            bodyKeywords = listOf("بانک کشاورزی", "کشاورزی"),
            bins = listOf("603770", "639217")),
        IranianBank("maskan", "بانک مسکن", "مسکن", 0xFFEA580C,
            senders = listOf("MASKAN", "BANKMASKAN", "BANK-MASKAN", "98200000080"),
            bodyKeywords = listOf("بانک مسکن", "مسکن"),
            bins = listOf("628023")),
        IranianBank("refah", "بانک رفاه کارگران", "رفاه", 0xFF0284C7,
            senders = listOf("REFAH", "BANKREFAH", "RB24", "98200000090", "200000090"),
            bodyKeywords = listOf("بانک رفاه", "رفاه کارگران"),
            bins = listOf("589463")),
        IranianBank("pasargad", "بانک پاسارگاد", "پاسارگاد", 0xFFF59E0B,
            senders = listOf("BPI", "PASARGAD", "WEPOD", "98100088100", "200088100"),
            bodyKeywords = listOf("بانک پاسارگاد", "پاسارگاد", "ویپاد"),
            bins = listOf("502229", "639347")),
        IranianBank("saman", "بانک سامان", "سامان", 0xFF0891B2,
            senders = listOf("SAMAN", "SAMANBANK", "SBBANK", "9820000"),
            bodyKeywords = listOf("بانک سامان", "سامان"),
            bins = listOf("621986")),
        IranianBank("parsian", "بانک پارسیان", "پارسیان", 0xFF9F1239,
            senders = listOf("PARSIAN", "PARSIANBANK", "98200000050"),
            bodyKeywords = listOf("بانک پارسیان", "پارسیان"),
            bins = listOf("622106", "639194", "627884")),
        IranianBank("eghtesad_novin", "بانک اقتصاد نوین", "اقتصاد نوین", 0xFF6D28D9,
            senders = listOf("ENBANK", "EN", "EGHTESADNOVIN"),
            bodyKeywords = listOf("اقتصاد نوین", "اقتصادنوین"),
            bins = listOf("627412")),
        IranianBank("shahr", "بانک شهر", "شهر", 0xFFBE123C,
            senders = listOf("SHAHR", "SHAHRBANK", "CITYBANK"),
            bodyKeywords = listOf("بانک شهر"),
            bins = listOf("502806", "504706")),
        IranianBank("sina", "بانک سینا", "سینا", 0xFF0D9488,
            senders = listOf("SINA", "SINABANK"),
            bodyKeywords = listOf("بانک سینا"),
            bins = listOf("639346")),
        IranianBank("karafarin", "بانک کارآفرین", "کارآفرین", 0xFF0F766E,
            senders = listOf("KARAFARIN", "KBBANK"),
            bodyKeywords = listOf("بانک کارآفرین", "کارآفرین"),
            bins = listOf("627488", "502910")),
        IranianBank("sarmayeh", "بانک سرمایه", "سرمایه", 0xFF4F46E5,
            senders = listOf("SARMAYEH", "SBANK"),
            bodyKeywords = listOf("بانک سرمایه"),
            bins = listOf("639607")),
        IranianBank("dey", "بانک دی", "دی", 0xFF0284C7,
            senders = listOf("DAY", "DEY", "BANKDEY"),
            bodyKeywords = listOf("بانک دی"),
            bins = listOf("502938")),
        IranianBank("gardeshgari", "بانک گردشگری", "گردشگری", 0xFFD97706,
            senders = listOf("GARDESHGARI", "TOURISMBANK", "TOBANK"),
            bodyKeywords = listOf("بانک گردشگری", "گردشگری", "توبانک"),
            bins = listOf("505416")),
        IranianBank("iran_zamin", "بانک ایران زمین", "ایران زمین", 0xFF7C3AED,
            senders = listOf("IRANZAMIN", "IZBANK"),
            bodyKeywords = listOf("ایران زمین", "ایران‌زمین"),
            bins = listOf("505785")),
        IranianBank("middle_east", "بانک خاورمیانه", "خاورمیانه", 0xFF334155,
            senders = listOf("MEBANK", "MIDDLEEAST"),
            bodyKeywords = listOf("خاورمیانه"),
            bins = listOf("585947")),
        IranianBank("ayandeh", "بانک آینده", "آینده", 0xFF78350F,
            senders = listOf("AYANDEH", "BA", "ABANK"),
            bodyKeywords = listOf("بانک آینده", "آینده", "بانکینو"),
            bins = listOf("636214")),
        IranianBank("resalat", "بانک قرض‌الحسنه رسالت", "رسالت", 0xFF059669,
            senders = listOf("RESALAT", "RQBANK", "QRESALAT"),
            bodyKeywords = listOf("بانک رسالت", "رسالت"),
            bins = listOf("504172")),
        IranianBank("mehr_iran", "بانک قرض‌الحسنه مهر ایران", "مهر ایران", 0xFF16A34A,
            senders = listOf("MEHRIRAN", "QMB", "MEHR"),
            bodyKeywords = listOf("مهر ایران", "مهرایران"),
            bins = listOf("606373")),
        IranianBank("post_bank", "پست بانک ایران", "پست بانک", 0xFF15803D,
            senders = listOf("POSTBANK", "PBI"),
            bodyKeywords = listOf("پست بانک", "پست‌بانک"),
            bins = listOf("627760")),
        IranianBank("sanat_madan", "بانک صنعت و معدن", "صنعت و معدن", 0xFF475569,
            senders = listOf("BIM", "SANATMADAN"),
            bodyKeywords = listOf("صنعت و معدن"),
            bins = listOf("627961")),
        IranianBank("tosee_saderat", "بانک توسعه صادرات", "توسعه صادرات", 0xFF1E3A8A,
            senders = listOf("EDBI", "TOSEESADERAT"),
            bodyKeywords = listOf("توسعه صادرات"),
            bins = listOf("627648", "207177")),
        IranianBank("tosee_taavon", "بانک توسعه تعاون", "توسعه تعاون", 0xFF047857,
            senders = listOf("TTBANK", "TOSEETAAVON"),
            bodyKeywords = listOf("توسعه تعاون"),
            bins = listOf("502908")),
        IranianBank("melal", "مؤسسه اعتباری ملل", "ملل", 0xFF1D4ED8,
            senders = listOf("MELAL", "MELALBANK"),
            bodyKeywords = listOf("مؤسسه ملل", "موسسه ملل", "بانک ملل"),
            bins = listOf("606256")),
        IranianBank("noor", "مؤسسه اعتباری نور", "نور", 0xFF0369A1,
            senders = listOf("NOOR", "NOORBANK"),
            bodyKeywords = listOf("مؤسسه نور", "موسسه نور"),
            bins = listOf("507677")),
        IranianBank("iran_venezuela", "بانک مشترک ایران و ونزوئلا", "ایران‌ونزوئلا", 0xFF64748B,
            senders = listOf("IVBB"),
            bodyKeywords = listOf("ایران و ونزوئلا"),
            bins = listOf("581874"))
    )

    val UNKNOWN = IranianBank(
        id = "unknown",
        nameFa = "بانک نامشخص",
        shortNameFa = "نامشخص",
        brandColorHex = 0xFF64748B,
        senders = emptyList(),
        bodyKeywords = emptyList(),
        bins = emptyList()
    )

    fun byId(id: String?): IranianBank =
        ALL.firstOrNull { it.id == id } ?: UNKNOWN

    fun findByExactSender(sender: String): IranianBank? {
        val clean = PersianFormat.canonicalSenderAddress(sender)
        if (clean.isEmpty()) return null
        return ALL.firstOrNull { bank ->
            bank.senders.any { PersianFormat.canonicalSenderAddress(it) == clean }
        }
    }

    /** Every bank issuing cards with this BIN (some BINs are shared). */
    fun findAllByBin(digits: String): List<IranianBank> {
        if (digits.length < 6) return emptyList()
        val prefix = digits.take(6)
        return ALL.filter { it.bins.contains(prefix) }
    }

    /**
     * The bank for a BIN only when it is unambiguous. Shared BINs
     * (621986 = Saman/Blu, 610433 = Mellat/Dima) return null here; the
     * parser must corroborate those from the message itself instead of
     * guessing whichever bank happens to be listed first.
     */
    fun findByBin(digits: String): IranianBank? = findAllByBin(digits).singleOrNull()
}
