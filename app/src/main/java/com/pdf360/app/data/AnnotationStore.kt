package com.pdf360.app.data

import android.content.Context
import com.pdf360.app.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class AnnotationStore(context: Context) {

    private val dir = File(context.filesDir, "pdf360_annotations").apply { mkdirs() }
    private val savedSigFile = File(dir, "user_signature.json")

    fun load(bookId: String): BookAnnotations {
        val f = File(dir, "ann_${bookId}.json")
        if (!f.exists()) return BookAnnotations()
        return runCatching {
            val root = JSONObject(f.readText())
            val hArr = root.optJSONArray("highlights") ?: JSONArray()
            val highlights = (0 until hArr.length()).map { i ->
                val o = hArr.getJSONObject(i)
                HighlightRect(
                    id = o.optString("id", "h_$i"),
                    pageIndex = o.getInt("pageIndex"),
                    leftFrac = o.getDouble("leftFrac").toFloat(),
                    topFrac = o.getDouble("topFrac").toFloat(),
                    rightFrac = o.getDouble("rightFrac").toFloat(),
                    bottomFrac = o.getDouble("bottomFrac").toFloat(),
                    colorArgb = o.optLong("colorArgb", HighlightColorOption.YELLOW.argb),
                    isUnderline = o.optBoolean("isUnderline", false),
                    label = o.optString("label", "")
                )
            }

            val sArr = root.optJSONArray("strokes") ?: JSONArray()
            val strokes = (0 until sArr.length()).map { i ->
                val o = sArr.getJSONObject(i)
                val ptsArr = o.getJSONArray("points")
                val pts = (0 until ptsArr.length()).map { j ->
                    val p = ptsArr.getJSONArray(j)
                    p.getDouble(0).toFloat() to p.getDouble(1).toFloat()
                }
                InkStroke(
                    id = o.optString("id", "s_$i"),
                    pageIndex = o.getInt("pageIndex"),
                    pointsFrac = pts,
                    colorArgb = o.optLong("colorArgb", 0xFFD93829)
                )
            }

            val nArr = root.optJSONArray("notes") ?: JSONArray()
            val notes = (0 until nArr.length()).map { i ->
                val o = nArr.getJSONObject(i)
                StickyNoteItem(
                    id = o.optString("id", "n_$i"),
                    pageIndex = o.getInt("pageIndex"),
                    xFrac = o.getDouble("xFrac").toFloat(),
                    yFrac = o.getDouble("yFrac").toFloat(),
                    text = o.getString("text")
                )
            }

            val tbArr = root.optJSONArray("textBoxes") ?: JSONArray()
            val textBoxes = (0 until tbArr.length()).map { i ->
                val o = tbArr.getJSONObject(i)
                TextBoxAnnotation(
                    id = o.optString("id", "tb_$i"),
                    pageIndex = o.getInt("pageIndex"),
                    xFrac = o.getDouble("xFrac").toFloat(),
                    yFrac = o.getDouble("yFrac").toFloat(),
                    text = o.getString("text")
                )
            }

            val sigArr = root.optJSONArray("signatures") ?: JSONArray()
            val signatures = (0 until sigArr.length()).map { i ->
                val o = sigArr.getJSONObject(i)
                SignatureStamp(
                    id = o.optString("id", "sig_$i"),
                    pageIndex = o.getInt("pageIndex"),
                    xFrac = o.getDouble("xFrac").toFloat(),
                    yFrac = o.getDouble("yFrac").toFloat(),
                    strokesFrac = decodeStrokeList(o.getJSONArray("strokes"))
                )
            }

            val bmArr = root.optJSONArray("bookmarkedPages") ?: JSONArray()
            val bookmarks = (0 until bmArr.length()).map { i -> bmArr.getInt(i) }.distinct().sorted()

            BookAnnotations(highlights, strokes, notes, textBoxes, signatures, bookmarks)
        }.getOrDefault(BookAnnotations())
    }

    fun save(bookId: String, annotations: BookAnnotations) {
        val root = JSONObject().apply {
            put("highlights", JSONArray().apply {
                annotations.highlights.forEach { h ->
                    put(JSONObject().apply {
                        put("id", h.id)
                        put("pageIndex", h.pageIndex)
                        put("leftFrac", h.leftFrac.toDouble())
                        put("topFrac", h.topFrac.toDouble())
                        put("rightFrac", h.rightFrac.toDouble())
                        put("bottomFrac", h.bottomFrac.toDouble())
                        put("colorArgb", h.colorArgb)
                        put("isUnderline", h.isUnderline)
                        put("label", h.label)
                    })
                }
            })
            put("strokes", JSONArray().apply {
                annotations.strokes.forEach { s ->
                    put(JSONObject().apply {
                        put("id", s.id)
                        put("pageIndex", s.pageIndex)
                        put("colorArgb", s.colorArgb)
                        put("points", JSONArray().apply {
                            s.pointsFrac.forEach { (x, y) ->
                                put(JSONArray().apply { put(x.toDouble()); put(y.toDouble()) })
                            }
                        })
                    })
                }
            })
            put("notes", JSONArray().apply {
                annotations.notes.forEach { n ->
                    put(JSONObject().apply {
                        put("id", n.id)
                        put("pageIndex", n.pageIndex)
                        put("xFrac", n.xFrac.toDouble())
                        put("yFrac", n.yFrac.toDouble())
                        put("text", n.text)
                    })
                }
            })
            put("textBoxes", JSONArray().apply {
                annotations.textBoxes.forEach { tb ->
                    put(JSONObject().apply {
                        put("id", tb.id)
                        put("pageIndex", tb.pageIndex)
                        put("xFrac", tb.xFrac.toDouble())
                        put("yFrac", tb.yFrac.toDouble())
                        put("text", tb.text)
                    })
                }
            })
            put("signatures", JSONArray().apply {
                annotations.signatures.forEach { sig ->
                    put(JSONObject().apply {
                        put("id", sig.id)
                        put("pageIndex", sig.pageIndex)
                        put("xFrac", sig.xFrac.toDouble())
                        put("yFrac", sig.yFrac.toDouble())
                        put("strokes", encodeStrokeList(sig.strokesFrac))
                    })
                }
            })
            put("bookmarkedPages", JSONArray().apply {
                annotations.bookmarkedPages.distinct().sorted().forEach { put(it) }
            })
        }
        File(dir, "ann_${bookId}.json").writeText(root.toString())
    }

    fun saveReusableSignature(strokesFrac: List<List<Pair<Float, Float>>>) {
        savedSigFile.writeText(encodeStrokeList(strokesFrac).toString())
    }

    fun loadReusableSignature(): List<List<Pair<Float, Float>>> {
        if (!savedSigFile.exists()) return emptyList()
        return runCatching { decodeStrokeList(JSONArray(savedSigFile.readText())) }.getOrDefault(emptyList())
    }

    private fun encodeStrokeList(list: List<List<Pair<Float, Float>>>): JSONArray {
        return JSONArray().apply {
            list.forEach { stroke ->
                put(JSONArray().apply {
                    stroke.forEach { (x, y) ->
                        put(JSONArray().apply { put(x.toDouble()); put(y.toDouble()) })
                    }
                })
            }
        }
    }

    private fun decodeStrokeList(arr: JSONArray): List<List<Pair<Float, Float>>> {
        return (0 until arr.length()).map { i ->
            val s = arr.getJSONArray(i)
            (0 until s.length()).map { j ->
                val p = s.getJSONArray(j)
                p.getDouble(0).toFloat() to p.getDouble(1).toFloat()
            }
        }
    }
}
