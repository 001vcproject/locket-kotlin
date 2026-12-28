package com.example.core.config

/**
 * Centralized Supabase configuration for the dedicated
 * "Locket Kotlin" project (ref mthlcoisnwacsefgemwv, eu-central-1),
 * connected 2026-12-28. This is a SEPARATE project from the Flutter
 * Locket project; do not point this app at that project.
 *
 * Only the public anon/publishable key belongs here. NEVER embed a
 * service_role/secret key in the Android app: every table is behind
 * RLS and the anon role has no table grants at all.
 *
 * Email confirmation / email password-reset are intentionally OFF:
 * no custom SMTP is configured yet, so the server runs with
 * mailer_autoconfirm=true and registration is gated by the
 * first-admin bootstrap + invite codes instead. Flip the flags below
 * only together with real SMTP + the matching auth config.
 */
object SupabaseConfig {
    const val PROJECT_URL: String = "https://mthlcoisnwacsefgemwv.supabase.co"
    const val PUBLISHABLE_ANON_KEY: String = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Im10aGxjb2lzbndhY3NlZmdlbXd2Iiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTg0NDkxNzksImV4cCI6MjExNDAyNTE3OX0.xc4q62hZh9tvv-GrLStpawrRGqvULt9hcpHiXIEPvYI"
    const val AUTH_REDIRECT_URL: String = "locket://auth/callback"
    const val ENABLE_SUPABASE_BACKEND: Boolean = true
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
            "متصل به سرور همگام‌سازی لاکت"
        } else {
            "همگام‌سازی هنوز متصل نشده است (حالت محلی)"
        }
}
