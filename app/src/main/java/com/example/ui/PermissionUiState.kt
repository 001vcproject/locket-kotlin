package com.example.ui

/** H-13: what the Settings permissions section should show for one permission. */
enum class PermissionUiState {
    GRANTED,
    NOT_REQUESTED,
    DENIED,
    /** Denied with "don't ask again": only the system-settings fallback can grant it. */
    PERMANENTLY_DENIED
}

fun permissionUiState(
    granted: Boolean,
    hasRequested: Boolean,
    shouldShowRationale: Boolean
): PermissionUiState = when {
    granted -> PermissionUiState.GRANTED
    !hasRequested -> PermissionUiState.NOT_REQUESTED
    shouldShowRationale -> PermissionUiState.DENIED
    else -> PermissionUiState.PERMANENTLY_DENIED
}
