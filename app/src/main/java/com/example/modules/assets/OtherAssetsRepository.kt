package com.example.modules.assets

import com.example.core.data.AssetsDao
import com.example.core.data.LocketDatabase
import com.example.core.data.runAtomicMutation
import com.example.core.data.MarketRateEntity
import com.example.core.data.OtherAssetEntity
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppError
import com.example.core.util.AppResult
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

data class PortfolioValuation(
    val totalRial: Long,
    val valuedCount: Int,
    val unpricedCount: Int,
    val hasAnyRate: Boolean
)

/**
 * Repository for non-bank asset holdings (gold, coins, foreign currencies, custom assets)
 * with exact BigDecimal Rial valuation and sync-outbox integration.
 */
class OtherAssetsRepository(
    private val assetsDao: AssetsDao,
    private val onRecordChanged: (suspend (PlainSyncRecord) -> Unit)? = null,
    /**
     * Task B: wraps every mutation (data write + sync hook) in one Room
     * transaction. Production (AppContainer) always passes the open
     * encrypted database; null is only a DAO-only unit-test seam.
     */
    private val database: LocketDatabase? = null,
    /** Fired once after the outermost mutation transaction commits. */
    private val onTransactionCommitted: (suspend () -> Unit)? = null
) {
    private suspend fun <T> atomic(block: suspend () -> T): T =
        runAtomicMutation(database, onTransactionCommitted, block)
    fun observeAssets(accountId: String): Flow<List<OtherAssetEntity>> =
        assetsDao.observeOtherAssets(accountId)

    suspend fun saveAsset(
        accountId: String,
        assetKey: String,
        customName: String,
        unitFa: String,
        quantity: Double,
        manualUnitPriceRial: Long? = null,
        note: String = "",
        existing: OtherAssetEntity? = null
    ): AppResult<OtherAssetEntity> {
        if (!quantity.isFinite() || quantity <= 0.0) {
            return AppResult.Err(AppError.Validation("مقدار دارایی باید عددی بزرگ‌تر از صفر باشد."))
        }
        val cleanCustomName = customName.trim()
        if (assetKey == AssetCatalog.CUSTOM_KEY && cleanCustomName.isEmpty()) {
            return AppResult.Err(AppError.Validation("نام دارایی دلخواه را وارد کنید."))
        }
        if (manualUnitPriceRial != null && manualUnitPriceRial <= 0L) {
            return AppResult.Err(AppError.Validation("قیمت واحد باید بزرگ‌تر از صفر باشد."))
        }
        val spec = AssetCatalog.byKey(assetKey)
        val finalUnit = unitFa.trim().ifBlank { spec.unitFa }
        val now = System.currentTimeMillis()
        val entity = if (existing == null) {
            OtherAssetEntity(
                id = UUID.randomUUID().toString(),
                accountId = accountId,
                assetKey = assetKey,
                customName = cleanCustomName,
                unitFa = finalUnit,
                quantity = quantity,
                manualUnitPriceRial = if (assetKey == AssetCatalog.CUSTOM_KEY) manualUnitPriceRial else null,
                note = note.trim(),
                createdAt = now,
                updatedAt = now,
                version = 1L,
                deleted = false
            )
        } else {
            existing.copy(
                assetKey = assetKey,
                customName = cleanCustomName,
                unitFa = finalUnit,
                quantity = quantity,
                manualUnitPriceRial = if (assetKey == AssetCatalog.CUSTOM_KEY) manualUnitPriceRial else null,
                note = note.trim(),
                updatedAt = now,
                version = existing.version + 1L,
                deleted = false
            )
        }
        return atomic {
            assetsDao.upsertOtherAsset(entity)
            onRecordChanged?.invoke(SyncRecordSerializer.fromOtherAsset(entity))
            AppResult.Ok(entity)
        }
    }

    suspend fun deleteAsset(asset: OtherAssetEntity) = atomic {
        val now = System.currentTimeMillis()
        val tombstone = asset.copy(
            deleted = true,
            updatedAt = now,
            version = asset.version + 1L
        )
        assetsDao.upsertOtherAsset(tombstone)
        onRecordChanged?.invoke(SyncRecordSerializer.fromOtherAsset(tombstone))
    }

    companion object {
        private val MAX_LONG = BigDecimal.valueOf(Long.MAX_VALUE)

        /**
         * Resolves the live unit price in Rial for [asset].
         * Returns `null` when unavailable — NEVER fabricates a price.
         */
        fun unitPriceRial(
            asset: OtherAssetEntity,
            rates: Map<String, MarketRateEntity>
        ): Long? {
            return if (asset.assetKey == AssetCatalog.CUSTOM_KEY) {
                asset.manualUnitPriceRial?.takeIf { it > 0L }
            } else {
                rates[asset.assetKey]?.priceRial?.takeIf { it > 0L }
            }
        }

        /**
         * Exact BigDecimal valuation: `roundHalfUp(quantity × unitPriceRial)` in Rial.
         * Returns `null` if price or quantity is missing/invalid.
         */
        fun computeHoldingValueRial(quantity: Double, unitPriceRial: Long?): Long? {
            if (unitPriceRial == null || unitPriceRial <= 0L) return null
            if (!quantity.isFinite() || quantity <= 0.0) return null
            val product = BigDecimal.valueOf(quantity)
                .multiply(BigDecimal.valueOf(unitPriceRial))
                .setScale(0, RoundingMode.HALF_UP)
            return if (product > MAX_LONG) Long.MAX_VALUE else product.toLong()
        }

        fun computeHoldingValueRial(
            asset: OtherAssetEntity,
            rates: Map<String, MarketRateEntity>
        ): Long? = computeHoldingValueRial(asset.quantity, unitPriceRial(asset, rates))

        fun computePortfolioValuation(
            assets: List<OtherAssetEntity>,
            rates: Map<String, MarketRateEntity>
        ): PortfolioValuation {
            val active = assets.filter { !it.deleted }
            var total = BigDecimal.ZERO
            var valued = 0
            var unpriced = 0
            for (asset in active) {
                val value = computeHoldingValueRial(asset, rates)
                if (value != null) {
                    total = total.add(BigDecimal.valueOf(value))
                    valued++
                } else {
                    unpriced++
                }
            }
            val totalLong = if (total > MAX_LONG) Long.MAX_VALUE else total.toLong()
            return PortfolioValuation(
                totalRial = totalLong,
                valuedCount = valued,
                unpricedCount = unpriced,
                hasAnyRate = valued > 0 || rates.isNotEmpty()
            )
        }
    }
}
