package com.company.supportvisit.ui

import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import com.company.supportvisit.R
import com.company.supportvisit.data.SyncError
import com.company.supportvisit.data.SyncStatus
import com.company.supportvisit.data.VisitType

@get:StringRes
val SyncStatus.labelRes: Int
    get() = when (this) {
        SyncStatus.PENDING -> R.string.status_pending
        SyncStatus.PDF_UPLOADED -> R.string.status_pdf_uploaded
        SyncStatus.EMAILED -> R.string.status_emailed
        SyncStatus.FAILED -> R.string.status_failed
    }

@get:ColorRes
val SyncStatus.colorRes: Int
    get() = when (this) {
        SyncStatus.PENDING, SyncStatus.PDF_UPLOADED -> R.color.status_pending
        SyncStatus.EMAILED -> R.color.status_done
        SyncStatus.FAILED -> R.color.status_failed
    }

@get:StringRes
val SyncError.messageRes: Int
    get() = when (this) {
        SyncError.SIGN_IN_REQUIRED -> R.string.sync_error_sign_in
        SyncError.NETWORK -> R.string.sync_error_network
        SyncError.SERVER -> R.string.sync_error_server
        SyncError.UNKNOWN -> R.string.sync_error_unknown
        SyncError.TWO_STEP_REQUIRED -> R.string.sync_error_two_step
    }

@StringRes
fun VisitType.labelRes(): Int = when (this) {
    VisitType.INSTALLATION -> R.string.visit_type_installation
    VisitType.REPAIR -> R.string.visit_type_repair
    VisitType.MAINTENANCE -> R.string.visit_type_maintenance
    VisitType.REMOTE -> R.string.visit_type_remote
    VisitType.OTHER -> R.string.visit_type_other
}

@StringRes
fun com.company.supportvisit.data.ReceiptCategory.labelRes(): Int = when (this) {
    com.company.supportvisit.data.ReceiptCategory.FUEL -> R.string.receipt_cat_fuel
    com.company.supportvisit.data.ReceiptCategory.PARTS -> R.string.receipt_cat_parts
    com.company.supportvisit.data.ReceiptCategory.TOOLS -> R.string.receipt_cat_tools
    com.company.supportvisit.data.ReceiptCategory.SOFTWARE -> R.string.receipt_cat_software
    com.company.supportvisit.data.ReceiptCategory.PHONE -> R.string.receipt_cat_phone
    com.company.supportvisit.data.ReceiptCategory.OFFICE -> R.string.receipt_cat_office
    com.company.supportvisit.data.ReceiptCategory.MEALS -> R.string.receipt_cat_meals
    com.company.supportvisit.data.ReceiptCategory.TRAVEL -> R.string.receipt_cat_travel
    com.company.supportvisit.data.ReceiptCategory.SERVICES -> R.string.receipt_cat_services
    com.company.supportvisit.data.ReceiptCategory.OTHER -> R.string.receipt_cat_other
}
