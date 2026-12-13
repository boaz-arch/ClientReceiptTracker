package com.company.supportvisit

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.company.supportvisit.data.ClientEntity
import com.company.supportvisit.data.ReceiptCategory
import com.company.supportvisit.data.ReceiptEntity
import com.company.supportvisit.data.ReceiptScope
import com.company.supportvisit.databinding.ActivityReceiptEditBinding
import com.company.supportvisit.receipts.ReceiptOcr
import com.company.supportvisit.receipts.ReceiptParser
import com.company.supportvisit.settings.BillingSettings
import com.company.supportvisit.sync.SyncScheduler
import com.company.supportvisit.ui.applySystemBarInsets
import com.company.supportvisit.ui.labelRes
import com.company.supportvisit.ui.setUpBackBar
import com.company.supportvisit.utils.DateUtils
import com.company.supportvisit.utils.Money
import com.company.supportvisit.utils.PhotoCompressor
import com.google.android.material.datepicker.MaterialDatePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/**
 * One receipt: the photo, and what was read from it (date, total, VAT, business number), to
 * check and complete. Company or personal, a category, and optionally the client it was for.
 */
class ReceiptEditActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReceiptEditBinding

    private var existing: ReceiptEntity? = null
    private var imagePath: String? = null
    private var date: LocalDate = LocalDate.now()
    private var category = ReceiptCategory.OTHER
    private var clientId: String? = null
    private var clients: List<ClientEntity> = emptyList()
    private var saved = false
    private val categories = ReceiptCategory.entries
    private val vatPercent by lazy { BillingSettings.vatPercent(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReceiptEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarInsets()
        setUpBackBar()

        savedInstanceState?.getString(STATE_DATE)?.let { date = LocalDate.parse(it) }
        savedInstanceState?.getString(STATE_CATEGORY)?.let { c -> category = categories.firstOrNull { it.name == c } ?: category }
        clientId = savedInstanceState?.getString(STATE_CLIENT)

        binding.actCategory.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, categories.map { getString(it.labelRes()) }))
        binding.actCategory.setOnItemClickListener { _, _, position, _ -> category = categories[position] }
        binding.etDate.setOnClickListener { pickDate() }
        binding.btnCalcVat.text = getString(R.string.receipt_calc_vat, Money.quantity(vatPercent))
        binding.btnCalcVat.setOnClickListener {
            amount(binding.etTotal.text?.toString())?.let { binding.etVat.setText(fmt(ReceiptParser.vatOf(it, vatPercent))) }
        }
        binding.btnNoVat.setOnClickListener { binding.etVat.setText(fmt(0.0)) }
        binding.etTaxId.doAfterTextChanged { text -> fillFromHistory(text?.toString().orEmpty()) }
        binding.ivPhoto.setOnClickListener { viewPhoto() }
        binding.btnSave.setOnClickListener { save() }
        binding.btnDelete.setOnClickListener { confirmDelete() }

        lifecycleScope.launch {
            clients = app.clientRepository.getClients()
            binding.actClient.setAdapter(
                ArrayAdapter(this@ReceiptEditActivity, android.R.layout.simple_dropdown_item_1line,
                    listOf(getString(R.string.receipt_no_client)) + clients.map { it.name })
            )
            binding.actClient.setOnItemClickListener { _, _, position, _ -> clientId = clients.getOrNull(position - 1)?.id }
            binding.actVendor.setAdapter(
                ArrayAdapter(this@ReceiptEditActivity, android.R.layout.simple_dropdown_item_1line, app.receiptRepository.vendors())
            )

            val id = intent.getStringExtra(EXTRA_ID)
            if (id != null) {
                val r = app.receiptRepository.getById(id)
                if (r == null) {
                    finish()
                    return@launch
                }
                existing = r
                imagePath = r.imagePath
                if (savedInstanceState == null) show(r)
                binding.btnDelete.isVisible = true
            } else {
                imagePath = intent.getStringExtra(EXTRA_IMAGE)
                val scope = intent.getStringExtra(EXTRA_SCOPE)
                binding.scopeToggle.check(if (scope == ReceiptScope.PERSONAL.name) R.id.btnScopePersonal else R.id.btnScopeCompany)
                showDate()
                showCategory()
                if (savedInstanceState == null) readPhoto()
            }
            showClient()
            showPhoto()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_DATE, date.toString())
        outState.putString(STATE_CATEGORY, category.name)
        outState.putString(STATE_CLIENT, clientId)
    }

    override fun onDestroy() {
        // A new receipt that was never saved: don't keep its photo.
        if (isFinishing && !saved && existing == null) imagePath?.let { File(it).delete() }
        super.onDestroy()
    }

    private fun show(r: ReceiptEntity) {
        binding.scopeToggle.check(if (r.scope == ReceiptScope.PERSONAL) R.id.btnScopePersonal else R.id.btnScopeCompany)
        date = runCatching { LocalDate.parse(r.date) }.getOrDefault(LocalDate.now())
        showDate()
        binding.actVendor.setText(r.vendor, false)
        binding.etTaxId.setText(r.vendorTaxId)
        category = r.category
        showCategory()
        binding.etTotal.setText(fmt(r.total))
        binding.etVat.setText(fmt(r.vat))
        binding.etDescription.setText(r.description)
        clientId = r.clientId
    }

    private fun showDate() = binding.etDate.setText(DateUtils.formatForDisplay(date.toString()))

    private fun showCategory() = binding.actCategory.setText(getString(category.labelRes()), false)

    private fun showClient() {
        val name = clients.firstOrNull { it.id == clientId }?.name ?: getString(R.string.receipt_no_client)
        binding.actClient.setText(name, false)
    }

    private fun showPhoto() {
        val path = imagePath ?: return
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { PhotoCompressor.loadScaled(path, 1200) }
            if (bitmap != null) binding.ivPhoto.setImageBitmap(bitmap)
        }
    }

    /** Reads the photo and fills in what it finds. Everything stays editable. */
    private fun readPhoto() {
        val path = imagePath ?: return
        binding.tvOcrStatus.isVisible = true
        binding.tvOcrStatus.setText(R.string.receipt_reading)
        lifecycleScope.launch {
            val text = ReceiptOcr.read(this@ReceiptEditActivity, Uri.fromFile(File(path)))
            val guess = text?.let { ReceiptParser.parse(it, vatPercent) }
            if (guess == null || (guess.total == null && guess.date == null && guess.vendorTaxId == null)) {
                binding.tvOcrStatus.setText(R.string.receipt_read_nothing)
                return@launch
            }
            guess.date?.let { date = it; showDate() }
            guess.total?.let { binding.etTotal.setText(fmt(it)) }
            (guess.vat ?: guess.total?.let { ReceiptParser.vatOf(it, vatPercent) })?.let { binding.etVat.setText(fmt(it)) }
            guess.vendorTaxId?.let { binding.etTaxId.setText(it) } // also fills the name and category from earlier receipts
            if (binding.actVendor.text.isNullOrBlank()) guess.vendor?.let { binding.actVendor.setText(it, false) }
            binding.tvOcrStatus.setText(R.string.receipt_read_done)
        }
    }

    /** A business seen before: its name and category, so they're typed only once. */
    private fun fillFromHistory(taxId: String) {
        if (taxId.length != 9 || !ReceiptParser.isValidIsraeliId(taxId)) return
        lifecycleScope.launch {
            val last = app.receiptRepository.latestForTaxId(taxId) ?: return@launch
            if (binding.actVendor.text.isNullOrBlank()) binding.actVendor.setText(last.vendor, false)
            if (category == ReceiptCategory.OTHER) {
                category = last.category
                showCategory()
            }
        }
    }

    private fun pickDate() {
        val picker = MaterialDatePicker.Builder.datePicker()
            .setTitleText(R.string.label_date)
            .setSelection(date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            .build()
        picker.addOnPositiveButtonClickListener { millis ->
            date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
            showDate()
        }
        picker.show(supportFragmentManager, "receipt_date")
    }

    private fun viewPhoto() {
        val path = imagePath ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", File(path))
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.receipt_no_viewer, Toast.LENGTH_SHORT).show()
        }
    }

    private fun save() {
        val total = amount(binding.etTotal.text?.toString())
        if (total == null || total <= 0) {
            binding.etTotal.error = getString(R.string.receipt_total_required)
            return
        }
        val vat = amount(binding.etVat.text?.toString()) ?: 0.0
        if (vat < 0 || vat >= total) {
            binding.etVat.error = getString(R.string.receipt_vat_invalid)
            return
        }
        val taxId = binding.etTaxId.text?.toString()?.filter { it.isDigit() }.orEmpty()
        val scope = if (binding.scopeToggle.checkedButtonId == R.id.btnScopePersonal) ReceiptScope.PERSONAL else ReceiptScope.COMPANY
        val base = existing ?: ReceiptEntity(id = "", date = date.toString(), currency = BillingSettings.currency(this))
        val receipt = base.copy(
            scope = scope,
            date = date.toString(),
            vendor = binding.actVendor.text?.toString().orEmpty(),
            vendorTaxId = taxId,
            category = category,
            total = total,
            vat = vat,
            description = binding.etDescription.text?.toString().orEmpty(),
            clientId = clientId,
            imagePath = imagePath
        )
        binding.btnSave.isEnabled = false
        lifecycleScope.launch {
            app.receiptRepository.save(receipt)
            saved = true
            SyncScheduler.enqueue(this@ReceiptEditActivity)
            Toast.makeText(this@ReceiptEditActivity, R.string.receipt_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun confirmDelete() {
        val r = existing ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.receipt_delete)
            .setMessage(R.string.receipt_delete_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.receipt_delete) { _, _ ->
                lifecycleScope.launch {
                    app.receiptRepository.delete(r.id)
                    SyncScheduler.enqueue(this@ReceiptEditActivity)
                    finish()
                }
            }
            .show()
    }

    private fun amount(text: String?): Double? = text?.trim()?.replace(',', '.')?.toDoubleOrNull()

    private fun fmt(v: Double) = "%.2f".format(Locale.US, v)

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_IMAGE = "image"
        private const val EXTRA_SCOPE = "scope"
        private const val STATE_DATE = "date"
        private const val STATE_CATEGORY = "category"
        private const val STATE_CLIENT = "client"

        fun new(context: Context, imagePath: String, scope: ReceiptScope) =
            Intent(context, ReceiptEditActivity::class.java).putExtra(EXTRA_IMAGE, imagePath).putExtra(EXTRA_SCOPE, scope.name)

        fun edit(context: Context, id: String) = Intent(context, ReceiptEditActivity::class.java).putExtra(EXTRA_ID, id)
    }
}
