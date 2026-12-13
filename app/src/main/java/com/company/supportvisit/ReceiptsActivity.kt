package com.company.supportvisit

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.LruCache
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.company.supportvisit.data.ReceiptEntity
import com.company.supportvisit.data.ReceiptScope
import com.company.supportvisit.databinding.ActivityReceiptsBinding
import com.company.supportvisit.databinding.ItemReceiptBinding
import com.company.supportvisit.receipts.ReceiptCapture
import com.company.supportvisit.receipts.ReceiptReport
import com.company.supportvisit.receipts.ReceiptSummary
import com.company.supportvisit.repository.ReceiptPeriod
import com.company.supportvisit.ui.applySystemBarInsets
import com.company.supportvisit.ui.labelRes
import com.company.supportvisit.ui.setUpBackBar
import com.company.supportvisit.utils.DateUtils
import com.company.supportvisit.utils.Money
import com.company.supportvisit.utils.PhotoCompressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.YearMonth

/**
 * Receipts: company and personal expenses kept apart, by month or year, with totals and VAT.
 * Scan a receipt, or send the period's report (PDF, or ZIP with Excel and photos) to the accountant.
 */
class ReceiptsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReceiptsBinding

    private data class Filter(val scope: ReceiptScope, val month: YearMonth, val wholeYear: Boolean) {
        val period: ReceiptPeriod
            get() = ReceiptSummary.periodOf(if (wholeYear) null else month, month.year).let { (from, to) -> ReceiptPeriod(from, to) }
    }

    private val filter = MutableStateFlow(Filter(ReceiptScope.COMPANY, YearMonth.now(), wholeYear = false))
    private var current: List<ReceiptEntity> = emptyList()

    private val adapter by lazy { ReceiptAdapter(lifecycleScope) { startActivity(ReceiptEditActivity.edit(this, it.id)) } }

    /** Google's document scanner (crops and straightens the receipt). */
    private val scanner = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        ReceiptCapture.imageFrom(result.resultCode, result.data)?.let(::openNew)
    }

    /** Fallback without the scanner: the camera app, or a photo from the gallery. */
    private val cameraFile by lazy { File(File(filesDir, "camera").apply { mkdirs() }, "receipt.jpg") }
    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        if (saved) openNew(Uri.fromFile(cameraFile))
    }
    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(::openNew) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReceiptsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarInsets()
        setUpBackBar()

        binding.rvReceipts.layoutManager = LinearLayoutManager(this)
        binding.rvReceipts.adapter = adapter

        binding.scopeToggle.check(R.id.btnScopeCompany)
        binding.periodToggle.check(R.id.btnMonth)
        binding.scopeToggle.addOnButtonCheckedListener { _, id, checked ->
            if (checked) filter.value = filter.value.copy(scope = if (id == R.id.btnScopePersonal) ReceiptScope.PERSONAL else ReceiptScope.COMPANY)
        }
        binding.periodToggle.addOnButtonCheckedListener { _, id, checked ->
            if (checked) filter.value = filter.value.copy(wholeYear = id == R.id.btnYear)
        }
        binding.btnPrev.setOnClickListener { step(-1) }
        binding.btnNext.setOnClickListener { step(1) }
        binding.btnScan.setOnClickListener { scan() }
        binding.btnExport.setOnClickListener { export() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                filter.collectLatest { f ->
                    showPeriod(f)
                    app.receiptRepository.observe(f.scope, f.period).collect { list ->
                        current = list
                        adapter.submitList(list)
                        binding.tvEmpty.isVisible = list.isEmpty()
                        showSummary(list)
                    }
                }
            }
        }
    }

    private fun step(by: Int) {
        val f = filter.value
        filter.value = f.copy(month = if (f.wholeYear) f.month.plusYears(by.toLong()) else f.month.plusMonths(by.toLong()))
    }

    private fun showPeriod(f: Filter) {
        binding.tvPeriod.text = ReceiptSummary(f.scope, if (f.wholeYear) null else f.month, f.month.year, emptyList()).periodLabel()
    }

    private fun showSummary(list: List<ReceiptEntity>) {
        val currency = list.firstOrNull()?.currency ?: "ILS"
        binding.tvSummary.text = getString(
            R.string.receipts_summary,
            resources.getQuantityString(R.plurals.receipts_count_plural, list.size, list.size),
            Money.format(list.sumOf { it.total }, currency),
            Money.format(list.sumOf { it.vat }, currency)
        )
    }

    // region Scanning

    private fun scan() {
        ReceiptCapture.start(this, scanner) { showFallbackChoice() }
    }

    private fun showFallbackChoice() {
        AlertDialog.Builder(this)
            .setTitle(R.string.receipts_scan)
            .setItems(arrayOf(getString(R.string.receipt_take_photo), getString(R.string.receipt_pick_photo))) { _, which ->
                if (which == 0) {
                    val uri = FileProvider.getUriForFile(this, "$packageName.provider", cameraFile)
                    try {
                        takePicture.launch(uri)
                    } catch (e: ActivityNotFoundException) {
                        Toast.makeText(this, R.string.no_camera_app, Toast.LENGTH_LONG).show()
                    }
                } else {
                    pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
            .show()
    }

    /** Keeps a copy of the photo and opens the new receipt (the text is read there). */
    private fun openNew(image: Uri) {
        binding.progress.isVisible = true
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching { PhotoCompressor.compress(this@ReceiptsActivity, image, app.receiptRepository.imageDir(), maxSide = 2400) }.getOrNull()
            }
            binding.progress.isVisible = false
            if (file == null) {
                Toast.makeText(this@ReceiptsActivity, R.string.receipt_photo_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            startActivity(ReceiptEditActivity.new(this@ReceiptsActivity, file.path, filter.value.scope))
        }
    }

    // endregion

    // region Sending to the accountant

    private fun export() {
        if (current.isEmpty()) {
            Toast.makeText(this, R.string.receipts_none, Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.receipts_send)
            .setItems(arrayOf(getString(R.string.receipts_send_pdf), getString(R.string.receipts_send_zip))) { _, which -> share(zip = which == 1) }
            .show()
    }

    private fun share(zip: Boolean) {
        val f = filter.value
        binding.progress.isVisible = true
        lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val receipts = app.receiptRepository.get(f.scope, f.period)
                    val clients = app.clientRepository.getClients().associate { it.id to it.name }
                    val summary = ReceiptSummary(f.scope, if (f.wholeYear) null else f.month, f.month.year, receipts)
                    val dir = File(cacheDir, "preview/receipts").apply { deleteRecursively(); mkdirs() }
                    if (zip) ReceiptReport.writeZip(this@ReceiptsActivity, summary, dir, clients)
                    else ReceiptReport.writePdf(this@ReceiptsActivity, summary, dir, clients)
                }
            }
            binding.progress.isVisible = false
            result.onSuccess { file ->
                val uri = FileProvider.getUriForFile(this@ReceiptsActivity, "$packageName.provider", file)
                val send = Intent(Intent.ACTION_SEND)
                    .setType(if (zip) "application/zip" else "application/pdf")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension.replace('_', ' '))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, getString(R.string.receipts_send)))
            }.onFailure {
                Log.w(TAG, "Receipt report failed: ${it.javaClass.simpleName}")
                Toast.makeText(this@ReceiptsActivity, R.string.receipts_export_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    // endregion

    private class ReceiptAdapter(
        private val scope: CoroutineScope,
        private val onClick: (ReceiptEntity) -> Unit
    ) : ListAdapter<ReceiptEntity, ReceiptAdapter.ViewHolder>(DIFF) {

        private val thumbs = LruCache<String, Bitmap>(60)

        class ViewHolder(val binding: ItemReceiptBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ViewHolder(ItemReceiptBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val r = getItem(position)
            val context = holder.binding.root.context
            holder.binding.tvVendor.text = r.vendor.ifBlank { context.getString(R.string.receipt_no_vendor) }
            holder.binding.tvDetails.text = listOfNotNull(
                DateUtils.formatForDisplay(r.date),
                context.getString(r.category.labelRes()),
                r.description.takeIf { it.isNotBlank() }
            ).joinToString(" • ")
            holder.binding.tvAmount.text = Money.format(r.total, r.currency)
            holder.binding.root.setOnClickListener { onClick(r) }

            val path = r.imagePath
            holder.binding.ivThumb.tag = path
            holder.binding.ivThumb.setImageBitmap(path?.let { thumbs.get(it) })
            if (path != null && thumbs.get(path) == null) {
                scope.launch {
                    val bmp = withContext(Dispatchers.IO) { PhotoCompressor.loadScaled(path, 200) } ?: return@launch
                    thumbs.put(path, bmp)
                    if (holder.binding.ivThumb.tag == path) holder.binding.ivThumb.setImageBitmap(bmp)
                }
            }
        }

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<ReceiptEntity>() {
                override fun areItemsTheSame(a: ReceiptEntity, b: ReceiptEntity) = a.id == b.id
                override fun areContentsTheSame(a: ReceiptEntity, b: ReceiptEntity) = a == b
            }
        }
    }

    companion object {
        private const val TAG = "Receipts"

        fun intent(context: Context) = Intent(context, ReceiptsActivity::class.java)
    }
}
