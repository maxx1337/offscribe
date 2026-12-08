package de.offscribe.android.recording

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.graphics.Typeface
import androidx.core.content.FileProvider
import de.offscribe.core.export.ExportDocument
import de.offscribe.core.export.ExportFormat
import de.offscribe.core.export.TranscriptExport
import de.offscribe.core.speakers.SpeakerReview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the user can share from one recording (E-018). */
enum class ExportKind(val label: String, val needsTranscript: Boolean) {
    TEXT("Text (.txt)", true),
    PDF("PDF", true),
    SRT("Untertitel (.srt)", true),
    VTT("Untertitel (.vtt)", true),
    AUDIO("Audio", false),
}

/**
 * Export through the system share sheet, only on the user's explicit tap (E-018). The file goes to `cache/export/`
 * (removed after a day, see [clear]) and is handed out read-only to the chosen app through a FileProvider limited
 * to that folder. Offscribe opens no
 * connection; voice prints, the speaker database and the Plaud original are never exported.
 */
object RecordingExport {
    private const val DIR = "export"
    private val DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm")

    class Prepared(val file: File, val mimeType: String)

    /** Kept a day after sharing at app start (receivers such as mail drafts may read late), an hour once a new one is made. */
    const val KEEP_AT_START_MILLIS = 24L * 60 * 60 * 1000
    const val KEEP_ON_NEW_MILLIS = 60L * 60 * 1000

    /** Removes files of shares older than [keepMillis]. */
    fun clear(context: Context, keepMillis: Long) {
        val limit = System.currentTimeMillis() - keepMillis
        File(context.cacheDir, DIR).listFiles()?.filter { it.lastModified() < limit }?.forEach { it.deleteRecursively() }
    }

    /** Writes the file for [kind]; throws with a reason the caller shows (e.g. storage full). */
    suspend fun prepare(context: Context, recording: StoredRecording, review: SpeakerReview?, audio: File, kind: ExportKind): Prepared =
        withContext(Dispatchers.IO) {
            clear(context, KEEP_ON_NEW_MILLIS)
            // One folder per share, so two exports of the same title do not overwrite each other.
            val dir = File(File(context.cacheDir, DIR), System.nanoTime().toString()).apply { mkdirs() }
            val title = recording.info.title
            when (kind) {
                ExportKind.AUDIO -> {
                    require(audio.isFile) { "Für diese Aufnahme gibt es noch kein abspielbares Audio" }
                    val extension = audio.extension.ifEmpty { "wav" }
                    val target = File(dir, TranscriptExport.fileName(title, extension))
                    audio.copyTo(target)
                    Prepared(target, if (extension == "ogg") "audio/ogg" else "audio/wav")
                }
                else -> {
                    val doc = document(recording, review)
                    if (kind == ExportKind.PDF) {
                        val target = File(dir, TranscriptExport.fileName(title, "pdf"))
                        writePdf(doc, target)
                        Prepared(target, "application/pdf")
                    } else {
                        val format = when (kind) {
                            ExportKind.SRT -> ExportFormat.SRT
                            ExportKind.VTT -> ExportFormat.VTT
                            else -> ExportFormat.TEXT
                        }
                        val target = File(dir, TranscriptExport.fileName(title, format.fileExtension))
                        target.writeText(TranscriptExport.render(doc, format))
                        Prepared(target, format.mimeType)
                    }
                }
            }
        }

    /** Opens the share sheet for [prepared]; the chosen app gets read access to this one file only. */
    fun share(context: Context, prepared: Prepared, title: String) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".export", prepared.file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = prepared.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            clipData = ClipData.newRawUri(prepared.file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Teilen").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun document(recording: StoredRecording, review: SpeakerReview?): ExportDocument {
        val pieces = requireNotNull(recording.transcript) { "Noch kein Transkript" }
        val date = DATE.format(Instant.ofEpochMilli(recording.info.startedAtMillis).atZone(ZoneId.systemDefault()))
        return ExportDocument.of(recording.info.title, date, pieces, review)
    }

    /** A4 pages, 2 cm margins; title, date, then one paragraph per piece. */
    private fun writePdf(doc: ExportDocument, target: File) {
        val pageWidth = 595
        val pageHeight = 842
        val margin = 56
        val width = pageWidth - 2 * margin
        val titlePaint = TextPaint().apply { isAntiAlias = true; textSize = 18f; typeface = Typeface.DEFAULT_BOLD }
        val metaPaint = TextPaint().apply { isAntiAlias = true; textSize = 10f; color = 0xFF555555.toInt() }
        val bodyPaint = TextPaint().apply { isAntiAlias = true; textSize = 11f }
        fun layout(text: CharSequence, paint: TextPaint) =
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()

        val blocks = buildList {
            add(layout(doc.title, titlePaint) to 6f)
            if (doc.dateText.isNotBlank()) add(layout(doc.dateText, metaPaint) to 14f)
            for (line in TranscriptExport.lines(doc)) {
                val text = "[${line.timestamp}] " + (line.speaker?.let { "$it: " } ?: "") + line.text
                add(layout(text, bodyPaint) to 6f)
            }
        }
        val pdf = PdfDocument()
        try {
            var number = 1
            var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, number).create())
            var y = margin.toFloat()
            for ((block, gap) in blocks) {
                // A paragraph longer than a page is split by lines.
                var line = 0
                while (line < block.lineCount) {
                    if (y + (block.getLineBottom(line) - block.getLineTop(line)) > pageHeight - margin) {
                        pdf.finishPage(page)
                        page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, ++number).create())
                        y = margin.toFloat()
                    }
                    // Draw as many following lines as fit on this page.
                    var last = line
                    while (last + 1 < block.lineCount && y + block.getLineBottom(last + 1) - block.getLineTop(line) <= pageHeight - margin) last++
                    val top = block.getLineTop(line).toFloat()
                    val bottom = block.getLineBottom(last).toFloat()
                    page.canvas.save()
                    page.canvas.translate(margin.toFloat(), y - top)
                    page.canvas.clipRect(0f, top, width.toFloat(), bottom)
                    block.draw(page.canvas)
                    page.canvas.restore()
                    y += bottom - top
                    line = last + 1
                }
                y += gap
            }
            pdf.finishPage(page)
            target.outputStream().use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }
}
