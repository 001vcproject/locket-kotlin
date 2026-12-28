package com.example.core.config

/**
 * SINGLE CENTRALIZED CONFIGURATION FOR FUTURE SUPABASE CONNECTION.
 *
 * Replace the placeholder strings below once you create a real Supabase project
 * and run `supabase/migrations/0001_locket_schema.sql`.
 *
 * Security warning:
 * - Only put the PUBLIC `anon` / publishable key here.
 * - NEVER embed a `service_role` key in the Android app.
 *
 * While placeholders remain unconfigured, Locket runs honestly in 100% local mode
 * using `LocalMockBackend`, with zero fake "synced" states and zero network errors.
 */
object SupabaseConfig {
    const val PROJECT_URL: String = "https://YOUR_PROJECT_ID.supabase.co"
    const val PUBLISHABLE_ANON_KEY: String = "YOUR_SUPABASE_PUBLISHABLE_ANON_KEY"
    const val AUTH_REDIRECT_URL: String = "locket://auth/callback"
    const val ENABLE_SUPABASE_BACKEND: Boolean = false
    const val PASSWORD_RESET_EMAIL_ENABLED: Boolean = false
    const val EMAIL_VERIFICATION_ENABLED: Boolean = false
    const val REALTIME_FOREGROUND_ONLY: Boolean = true

    val isConfigured: Boolean
        get() = ENABLE_SUPABASE_BACKEND &&
            PROJECT_URL.startsWith("https://") &&
            !PROJECT_URL.contains("YOUR_PROJECT_ID") &&
            PUBLISHABLE_ANON_KEY.isNotBlank() &&
            !PUBLISHABLE_ANON_KEY.contains("YOUR_SUPABASE")

    val statusSummaryFa: String
        get() = if (isConfigured) {
            "پیکربندی سرور وارد شده است"
        } else {
            "همگام‌سازی هنوز متصل نشده است (حالت محلی)"
        }
}
