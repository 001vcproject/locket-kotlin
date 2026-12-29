package com.example

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.AppSettingsStore
import com.example.core.data.MarketRateEntity
import com.example.core.notifications.LocketNotifications
import com.example.core.notifications.NotificationRateCache
import com.example.core.notifications.PersistentNotificationFormatter
import com.example.core.notifications.RateChangeKind
import com.example.modules.assets.AssetCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PersistentNotificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        NotificationRateCache.clear(context)
        AppSettingsStore(context).update {
            it.copy(
                notifRateKey1 = AssetCatalog.USD.key,
                notifRateKey2 = AssetCatalog.GOLD_18K.key
            )
        }
    }

    private fun collectTextViews(root: View): List<TextView> {
        val out = mutableListOf<TextView>()
        if (root is TextView) out.add(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) out.addAll(collectTextViews(root.getChildAt(i)))
        }
        return out
    }

    private fun collectImageViews(root: View): List<ImageView> {
        val out = mutableListOf<ImageView>()
        if (root is ImageView) out.add(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) out.addAll(collectImageViews(root.getChildAt(i)))
        }
        return out
    }

    @Test
    fun `default keys are USD and 18k Gold and resolveRateKeys prevents duplicates and invalid values`() {
        val (d1, d2) = PersistentNotificationFormatter.resolveRateKeys(null, null)
        assertEquals(AssetCatalog.USD.key, d1)
        assertEquals(AssetCatalog.GOLD_18K.key, d2)

        val (dup1, dup2) = PersistentNotificationFormatter.resolveRateKeys(
            AssetCatalog.EUR.key,
            AssetCatalog.EUR.key
        )
        assertEquals(AssetCatalog.EUR.key, dup1)
        assertNotEquals(dup1, dup2)
        assertEquals(AssetCatalog.GOLD_18K.key, dup2)

        val (gold1, gold2) = PersistentNotificationFormatter.resolveRateKeys(
            AssetCatalog.GOLD_18K.key,
            AssetCatalog.GOLD_18K.key
        )
        assertEquals(AssetCatalog.GOLD_18K.key, gold1)
        assertEquals(AssetCatalog.USD.key, gold2)

        val (bad1, bad2) = PersistentNotificationFormatter.resolveRateKeys("invalid_key", "custom")
        assertEquals(AssetCatalog.USD.key, bad1)
        assertEquals(AssetCatalog.GOLD_18K.key, bad2)
    }

    @Test
    fun `AppSettingsStore persists custom notification rate selection across instances`() {
        val store1 = AppSettingsStore(context)
        store1.update {
            it.copy(
                notifRateKey1 = AssetCatalog.COIN_EMAMI.key,
                notifRateKey2 = AssetCatalog.EUR.key
            )
        }
        val store2 = AppSettingsStore(context)
        assertEquals(AssetCatalog.COIN_EMAMI.key, store2.settings.value.notifRateKey1)
        assertEquals(AssetCatalog.EUR.key, store2.settings.value.notifRateKey2)
    }

    @Test
    fun `NotificationRateCache stores only valid public TGJU rates and round-trips cleanly`() {
        val now = 1_760_000_000_000L
        val usd = MarketRateEntity(
            assetKey = AssetCatalog.USD.key,
            priceRial = 825_000L,
            changePercent = 1.45,
            changeDirection = "UP",
            fetchedAt = now
        )
        val zeroBad = MarketRateEntity(
            assetKey = AssetCatalog.EUR.key,
            priceRial = 0L,
            fetchedAt = now
        )
        NotificationRateCache.saveRates(context, listOf(usd, zeroBad))

        val loaded = NotificationRateCache.loadRates(context)
        assertEquals(1, loaded.size)
        assertEquals(825_000L, loaded[AssetCatalog.USD.key]?.priceRial)
        assertEquals(1.45, loaded[AssetCatalog.USD.key]?.changePercent ?: 0.0, 0.001)
        assertEquals("UP", loaded[AssetCatalog.USD.key]?.changeDirection)
        assertNull(loaded[AssetCatalog.EUR.key])

        val rawPrefs = context.getSharedPreferences("locket_public_rates_cache", Context.MODE_PRIVATE).all.toString()
        assertFalse(rawPrefs.contains("balance"))
        assertFalse(rawPrefs.contains("total"))
        assertFalse(rawPrefs.contains("sms"))
    }

    @Test
    fun `formatter handles empty, fresh (under 3h), and stale (over 3h) states cleanly with no source wording`() {
        val now = 1_760_000_000_000L

        val empty = PersistentNotificationFormatter.buildModel(
            titleFa = "لاکت فعال است",
            rateKey1 = AssetCatalog.USD.key,
            rateKey2 = AssetCatalog.GOLD_18K.key,
            cachedRates = emptyMap(),
            nowMillis = now
        )
        assertFalse(empty.hasAnyRate)
        assertFalse(empty.isStale)
        assertEquals("در انتظار دریافت", empty.updatedTimeFa)
        assertEquals("", empty.compactTimeFa)

        val freshRates = mapOf(
            AssetCatalog.USD.key to MarketRateEntity(
                assetKey = AssetCatalog.USD.key,
                priceRial = 825_400L, // 82,540 Toman
                changePercent = 1.2,
                changeDirection = "UP",
                fetchedAt = now - 90 * 60_000L // 1.5h old — fresh inside 3h policy
            ),
            AssetCatalog.GOLD_18K.key to MarketRateEntity(
                assetKey = AssetCatalog.GOLD_18K.key,
                priceRial = 64_120_000L, // 6,412,000 Toman
                changePercent = 0.8,
                changeDirection = "DOWN",
                fetchedAt = now - 2 * 60 * 60_000L // 2h old — fresh inside 3h policy
            )
        )
        val fresh = PersistentNotificationFormatter.buildModel(
            titleFa = "لاکت فعال است",
            rateKey1 = AssetCatalog.USD.key,
            rateKey2 = AssetCatalog.GOLD_18K.key,
            cachedRates = freshRates,
            nowMillis = now
        )
        assertTrue(fresh.hasAnyRate)
        assertFalse("Rates inside 3h refresh window should not be flagged stale", fresh.isStale)
        assertFalse(fresh.updatedTimeFa.contains("ذخیره‌شده"))
        assertFalse(fresh.updatedTimeFa.contains("TGJU", ignoreCase = true))
        assertFalse(fresh.plainFallbackText.contains("ذخیره‌شده"))
        assertFalse(fresh.plainFallbackText.contains("TGJU", ignoreCase = true))
        assertEquals("82,540", fresh.first.priceText)
        assertEquals("\u200E82,540\u200E", fresh.first.priceLtrText)
        assertEquals(RateChangeKind.UP, fresh.first.changeKind)
        assertTrue(fresh.first.changeText.contains("▲ 1.2%"))
        assertEquals("6,412,000", fresh.second.priceText)
        assertEquals(RateChangeKind.DOWN, fresh.second.changeKind)
        assertTrue(fresh.second.changeText.contains("▼ 0.8%"))

        val staleRates = mapOf(
            AssetCatalog.USD.key to freshRates.getValue(AssetCatalog.USD.key).copy(
                fetchedAt = now - 4 * 60 * 60_000L // 4h old > 3h threshold
            ),
            AssetCatalog.GOLD_18K.key to freshRates.getValue(AssetCatalog.GOLD_18K.key).copy(
                fetchedAt = now - 5 * 60_000L
            )
        )
        val stale = PersistentNotificationFormatter.buildModel(
            titleFa = "لاکت فعال است",
            rateKey1 = AssetCatalog.USD.key,
            rateKey2 = AssetCatalog.GOLD_18K.key,
            cachedRates = staleRates,
            nowMillis = now
        )
        assertTrue("Any rate older than 3h must mark card stale", stale.isStale)
        assertTrue(stale.updatedTimeFa.contains("قدیمی"))
        assertTrue(stale.compactTimeFa.contains("قدیمی"))
    }

    @Test
    fun `notification uses Locket L small icon and cards contain NO logo and NO source wording`() {
        val now = 1_760_000_000_000L
        val rates = mapOf(
            AssetCatalog.COIN_EMAMI.key to MarketRateEntity(
                assetKey = AssetCatalog.COIN_EMAMI.key,
                priceRial = 750_000_000L, // 75,000,000 Toman
                changePercent = 2.3,
                changeDirection = "UP",
                fetchedAt = now - 2 * 60_000L
            ),
            AssetCatalog.EUR.key to MarketRateEntity(
                assetKey = AssetCatalog.EUR.key,
                priceRial = 910_000L, // 91,000 Toman
                changePercent = null,
                changeDirection = "FLAT",
                fetchedAt = now - 2 * 60_000L
            )
        )
        NotificationRateCache.saveRates(context, rates.values.toList())
        AppSettingsStore(context).update {
            it.copy(
                notifRateKey1 = AssetCatalog.COIN_EMAMI.key,
                notifRateKey2 = AssetCatalog.EUR.key
            )
        }

        LocketNotifications.ensureChannels(context)
        val notif = LocketNotifications.buildPersistentStatusNotification(
            context = context,
            nowMillis = now,
            useCustomLayout = true
        )

        // Small icon shown beside notification MUST be Locket's L mark resource.
        assertEquals(R.drawable.ic_locket_mark, notif.smallIcon.resId)

        val parent = FrameLayout(context)
        val collapsedView = notif.contentView.apply(context, parent)
        // NO logo ImageView inside the card (only hairline divider ImageView with null description).
        collectImageViews(collapsedView).forEach { iv ->
            assertNull("Collapsed card must not contain a logo image", iv.contentDescription)
            assertNull("Divider ImageView must not have a foreground logo drawable", iv.drawable)
        }
        val collapsedTexts = collectTextViews(collapsedView).joinToString(" | ") { it.text.toString() }
        assertFalse("No source label allowed in collapsed card: $collapsedTexts", collapsedTexts.contains("TGJU", ignoreCase = true))
        assertFalse("No 'ذخیره‌شده' allowed in collapsed card: $collapsedTexts", collapsedTexts.contains("ذخیره‌شده"))
        assertEquals("لاکت فعال است", collapsedView.findViewById<TextView>(R.id.notif_title).text.toString())
        assertEquals(AssetCatalog.COIN_EMAMI.shortTitleFa, collapsedView.findViewById<TextView>(R.id.notif_rate1_label).text.toString())
        assertTrue(collapsedView.findViewById<TextView>(R.id.notif_rate1_price).text.toString().contains("75,000,000"))
        assertEquals(AssetCatalog.EUR.shortTitleFa, collapsedView.findViewById<TextView>(R.id.notif_rate2_label).text.toString())
        assertTrue(collapsedView.findViewById<TextView>(R.id.notif_rate2_price).text.toString().contains("91,000"))
        assertEquals(View.VISIBLE, collapsedView.findViewById<TextView>(R.id.notif_updated_time).visibility)

        val expandedView = notif.bigContentView.apply(context, parent)
        collectImageViews(expandedView).forEach { iv ->
            assertNull("Expanded card must not contain a logo image", iv.contentDescription)
            assertNull("Divider ImageView must not have a foreground logo drawable", iv.drawable)
        }
        val expandedTexts = collectTextViews(expandedView).joinToString(" | ") { it.text.toString() }
        assertFalse("No source label allowed in expanded card: $expandedTexts", expandedTexts.contains("TGJU", ignoreCase = true))
        assertFalse("No 'ذخیره‌شده' allowed in expanded card: $expandedTexts", expandedTexts.contains("ذخیره‌شده"))
        assertFalse("No fluff subtitle allowed in expanded card: $expandedTexts", expandedTexts.contains("نرخ روز بازار"))
        assertEquals("لاکت فعال است", expandedView.findViewById<TextView>(R.id.notif_title).text.toString())
        assertEquals(AssetCatalog.COIN_EMAMI.titleFa, expandedView.findViewById<TextView>(R.id.notif_rate1_label).text.toString())
        assertTrue(expandedView.findViewById<TextView>(R.id.notif_rate1_price).text.toString().contains("75,000,000"))
        assertEquals(View.VISIBLE, expandedView.findViewById<TextView>(R.id.notif_rate1_delta).visibility)
        assertEquals(AssetCatalog.EUR.titleFa, expandedView.findViewById<TextView>(R.id.notif_rate2_label).text.toString())
        assertEquals(View.GONE, expandedView.findViewById<TextView>(R.id.notif_rate2_delta).visibility)
        assertTrue(expandedView.findViewById<TextView>(R.id.notif_updated_time).text.toString().contains("امروز"))
    }

    @Test
    fun `plain fallback mode omits custom RemoteViews and preserves title, rates, privacy, and tap intent`() {
        val now = 1_760_000_000_000L
        val rates = mapOf(
            AssetCatalog.USD.key to MarketRateEntity(
                assetKey = AssetCatalog.USD.key,
                priceRial = 800_000L,
                fetchedAt = now - 60_000L
            ),
            AssetCatalog.GOLD_18K.key to MarketRateEntity(
                assetKey = AssetCatalog.GOLD_18K.key,
                priceRial = 60_000_000L,
                fetchedAt = now - 60_000L
            )
        )
        LocketNotifications.ensureChannels(context)
        val notif = LocketNotifications.buildPersistentStatusNotification(
            context = context,
            ratesOverride = rates,
            nowMillis = now,
            useCustomLayout = false
        )

        assertNull("Fallback notification must not attach custom contentView", notif.contentView)
        assertNull("Fallback notification must not attach custom bigContentView", notif.bigContentView)
        assertEquals(R.drawable.ic_locket_mark, notif.smallIcon.resId)
        assertEquals("لاکت فعال است", notif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        val text = notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(text.contains("80,000"))
        assertTrue(text.contains("6,000,000"))
        assertFalse(text.contains("TGJU", ignoreCase = true))
        assertEquals(NotificationCompat.VISIBILITY_SECRET, notif.visibility)
        assertTrue((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertEquals(LocketNotifications.GROUP_BANK_SMS, notif.group)
        assertTrue((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0)
        assertNotNull("Tap action must open Locket", notif.contentIntent)
        val started = shadowOf(notif.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, started.component?.className)
    }

    @Test
    fun `persistent channel migrates to fresh IMPORTANCE_MIN silent secret while keeping L icon and separate reminders`() {
        val nm = context.getSystemService(NotificationManager::class.java)
        // Simulate an older install whose legacy channel had higher importance.
        val legacy = android.app.NotificationChannel(
            "locket_persistent_silent",
            "وضعیت لاکت",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(legacy)

        LocketNotifications.ensureChannels(context)
        assertNull("Legacy persistent channel should be deleted", nm.getNotificationChannel("locket_persistent_silent"))

        val persistentChannel = nm.getNotificationChannel(LocketNotifications.CHANNEL_PERSISTENT)
        assertNotNull(persistentChannel)
        assertEquals(NotificationManager.IMPORTANCE_MIN, persistentChannel.importance)
        assertFalse(persistentChannel.canShowBadge())
        assertEquals(Notification.VISIBILITY_SECRET, persistentChannel.lockscreenVisibility)

        val persistentNotif = LocketNotifications.buildPersistentStatusNotification(context)
        assertEquals(R.drawable.ic_locket_mark, persistentNotif.smallIcon.resId)
        assertEquals(NotificationCompat.GROUP_ALERT_CHILDREN, persistentNotif.groupAlertBehavior)
        assertTrue((persistentNotif.flags and Notification.FLAG_LOCAL_ONLY) != 0)
        assertTrue((persistentNotif.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
        assertEquals(NotificationCompat.BADGE_ICON_NONE, persistentNotif.badgeIconType)

        val reminderChannel = nm.getNotificationChannel(LocketNotifications.CHANNEL_REMINDERS)
        assertNotNull(reminderChannel)
        assertNotEquals(LocketNotifications.CHANNEL_PERSISTENT, LocketNotifications.CHANNEL_REMINDERS)
        assertEquals(Notification.VISIBILITY_PRIVATE, reminderChannel.lockscreenVisibility)

        val txNotif = LocketNotifications.buildSilentTransactionNotification(context, "tx_test_1")
        assertEquals(LocketNotifications.GROUP_BANK_SMS, txNotif.group)
        assertEquals(NotificationCompat.VISIBILITY_SECRET, txNotif.visibility)
    }

    @Test
    fun `light and dark mode color qualifiers both resolve distinct card surfaces`() {
        val lightColor = ContextCompat.getColor(context, R.color.notif_card_bg)
        val nightConfig = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        val nightContext = context.createConfigurationContext(nightConfig)
        val darkColor = ContextCompat.getColor(nightContext, R.color.notif_card_bg)

        assertNotEquals("Light and dark notification card backgrounds must differ", lightColor, darkColor)
        assertNotEquals(
            ContextCompat.getColor(context, R.color.notif_text_primary),
            ContextCompat.getColor(nightContext, R.color.notif_text_primary)
        )
    }
}
