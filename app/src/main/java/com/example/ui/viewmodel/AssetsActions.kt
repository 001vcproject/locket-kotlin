package com.example.ui.viewmodel

import com.example.core.data.OtherAssetEntity
import com.example.core.util.AppError
import com.example.core.util.AppResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * ViewModel delegate for non-bank asset CRUD and manual/automatic TGJU rate refreshes.
 */
internal class AssetsActions(private val host: VmActionHost) {

    fun refreshOnAppOpen() {
        val repo = host.container.marketRatesRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.refreshIfNeeded(force = true)
        }
    }

    fun refreshMarketRates(force: Boolean = false) {
        val repo = host.container.marketRatesRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            val updated = repo.refreshIfNeeded(force = force)
            if (force) {
                val st = repo.status.value
                when {
                    updated -> host.emitToast("نرخ‌های روز به‌روزرسانی شد.")
                    st.errorFa != null -> host.emitToast(st.errorFa)
                    else -> host.emitToast("نرخ‌ها به‌روز هستند؛ چند لحظه دیگر دوباره امتحان کنید.")
                }
            }
        }
    }

    fun saveOtherAsset(
        assetKey: String,
        customName: String,
        unitFa: String,
        quantity: Double,
        manualUnitPriceRial: Long?,
        note: String,
        existing: OtherAssetEntity?,
        onDone: (AppError?) -> Unit
    ) {
        val accId = host.settings.value.activeAccountId ?: return
        val repo = host.container.otherAssetsRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            when (val res = repo.saveAsset(
                accountId = accId,
                assetKey = assetKey,
                customName = customName,
                unitFa = unitFa,
                quantity = quantity,
                manualUnitPriceRial = manualUnitPriceRial,
                note = note,
                existing = existing
            )) {
                is AppResult.Ok -> {
                    host.emitToast(if (existing == null) "دارایی ثبت شد." else "تغییرات دارایی ذخیره شد.")
                    onDone(null)
                }
                is AppResult.Err -> onDone(res.error)
            }
        }
    }

    fun deleteOtherAsset(asset: OtherAssetEntity) {
        val repo = host.container.otherAssetsRepository ?: return
        host.scope.launch(Dispatchers.IO) {
            repo.deleteAsset(asset)
            host.emitToast("دارایی حذف شد.")
        }
    }
}
