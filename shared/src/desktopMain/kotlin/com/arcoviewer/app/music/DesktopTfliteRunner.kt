package com.arcoviewer.app.music

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Compact pure-Kotlin TFLite FlatBuffer (`TFL3`) CPU inference engine for `music_symbols.tflite`.
 * Executes the exact 132 KB Float16 CNN directly on JVM without any native DLLs,
 * guaranteeing identical predictions on Windows x64, Windows ARM64, macOS, and Linux.
 *
 * shortcut: implements the 8 standard TFLite ops used by `ArcoMusicSymbolCNN` (DEQUANTIZE, CONV_2D,
 * DEPTHWISE_CONV_2D, MAX_POOL_2D, MEAN, RESHAPE, FULLY_CONNECTED, SOFTMAX); extend if new model layers are added.
 */
class DesktopTfliteRunner private constructor(
    private val inputTensorIndex: Int,
    private val outputTensorIndex: Int,
    private val tensorCount: Int,
    private val tensorShapes: Array<IntArray>,
    private val constantFloatTensors: Map<Int, FloatArray>,
    private val constantIntTensors: Map<Int, IntArray>,
    private val ops: List<OpNode>,
) {
    private sealed interface OpNode {
        data class Conv2D(
            val inputIdx: Int,
            val filterIdx: Int,
            val biasIdx: Int,
            val outputIdx: Int,
            val paddingSame: Boolean,
            val strideW: Int,
            val strideH: Int,
            val activation: Int,
        ) : OpNode

        data class DepthwiseConv2D(
            val inputIdx: Int,
            val filterIdx: Int,
            val biasIdx: Int,
            val outputIdx: Int,
            val paddingSame: Boolean,
            val strideW: Int,
            val strideH: Int,
            val depthMultiplier: Int,
            val activation: Int,
        ) : OpNode

        data class MaxPool2D(
            val inputIdx: Int,
            val outputIdx: Int,
            val paddingSame: Boolean,
            val strideW: Int,
            val strideH: Int,
            val filterW: Int,
            val filterH: Int,
            val activation: Int,
        ) : OpNode

        data class Mean(
            val inputIdx: Int,
            val axesIdx: Int,
            val outputIdx: Int,
        ) : OpNode

        data class Reshape(
            val inputIdx: Int,
            val outputIdx: Int,
        ) : OpNode

        data class FullyConnected(
            val inputIdx: Int,
            val weightsIdx: Int,
            val biasIdx: Int,
            val outputIdx: Int,
            val activation: Int,
        ) : OpNode

        data class Softmax(
            val inputIdx: Int,
            val outputIdx: Int,
            val beta: Float,
        ) : OpNode
    }

    fun run(input: FloatArray): FloatArray {
        val slots = arrayOfNulls<FloatArray>(tensorCount)
        for ((idx, data) in constantFloatTensors) {
            slots[idx] = data
        }
        slots[inputTensorIndex] = input

        for (op in ops) {
            when (op) {
                is OpNode.Conv2D -> {
                    val x = slots[op.inputIdx]!!
                    val w = slots[op.filterIdx]!!
                    val b = if (op.biasIdx >= 0) slots[op.biasIdx] else null
                    val inShape = tensorShapes[op.inputIdx]
                    val fShape = tensorShapes[op.filterIdx]
                    val outShape = tensorShapes[op.outputIdx]
                    slots[op.outputIdx] = runConv2D(
                        x, inShape[1], inShape[2], inShape[3],
                        w, fShape[0], fShape[1], fShape[2],
                        b, outShape[1], outShape[2],
                        op.paddingSame, op.strideH, op.strideW, op.activation,
                    )
                }
                is OpNode.DepthwiseConv2D -> {
                    val x = slots[op.inputIdx]!!
                    val w = slots[op.filterIdx]!!
                    val b = if (op.biasIdx >= 0) slots[op.biasIdx] else null
                    val inShape = tensorShapes[op.inputIdx]
                    val fShape = tensorShapes[op.filterIdx]
                    val outShape = tensorShapes[op.outputIdx]
                    slots[op.outputIdx] = runDepthwiseConv2D(
                        x, inShape[1], inShape[2], inShape[3],
                        w, fShape[1], fShape[2], fShape[3],
                        b, outShape[1], outShape[2],
                        op.paddingSame, op.strideH, op.strideW, op.depthMultiplier, op.activation,
                    )
                }
                is OpNode.MaxPool2D -> {
                    val x = slots[op.inputIdx]!!
                    val inShape = tensorShapes[op.inputIdx]
                    val outShape = tensorShapes[op.outputIdx]
                    slots[op.outputIdx] = runMaxPool2D(
                        x, inShape[1], inShape[2], inShape[3],
                        outShape[1], outShape[2],
                        op.filterH, op.filterW, op.strideH, op.strideW, op.paddingSame, op.activation,
                    )
                }
                is OpNode.Mean -> {
                    val x = slots[op.inputIdx]!!
                    val inShape = tensorShapes[op.inputIdx]
                    val axes = constantIntTensors[op.axesIdx] ?: intArrayOf(1, 2)
                    slots[op.outputIdx] = runMeanNHWC(x, inShape, axes)
                }
                is OpNode.Reshape -> {
                    slots[op.outputIdx] = slots[op.inputIdx]!!
                }
                is OpNode.FullyConnected -> {
                    val x = slots[op.inputIdx]!!
                    val w = slots[op.weightsIdx]!!
                    val b = if (op.biasIdx >= 0) slots[op.biasIdx] else null
                    val wShape = tensorShapes[op.weightsIdx]
                    slots[op.outputIdx] = runFullyConnected(x, w, b, wShape[0], wShape[1], op.activation)
                }
                is OpNode.Softmax -> {
                    slots[op.outputIdx] = runSoftmax(slots[op.inputIdx]!!, op.beta)
                }
            }
        }
        return slots[outputTensorIndex] ?: FloatArray(0)
    }

    private fun runConv2D(
        input: FloatArray,
        inH: Int,
        inW: Int,
        inC: Int,
        filter: FloatArray,
        outC: Int,
        kH: Int,
        kW: Int,
        bias: FloatArray?,
        outH: Int,
        outW: Int,
        paddingSame: Boolean,
        strideH: Int,
        strideW: Int,
        activation: Int,
    ): FloatArray {
        val padTop = if (paddingSame) max((outH - 1) * strideH + kH - inH, 0) / 2 else 0
        val padLeft = if (paddingSame) max((outW - 1) * strideW + kW - inW, 0) / 2 else 0
        val out = FloatArray(outH * outW * outC)
        val filterStrideO = kH * kW * inC

        // Fast path for 1x1 pointwise convolutions (dominant compute in SeparableConv2D).
        if (kH == 1 && kW == 1 && strideH == 1 && strideW == 1 && padTop == 0 && padLeft == 0) {
            val spatial = outH * outW
            for (s in 0 until spatial) {
                val inBase = s * inC
                val outBase = s * outC
                for (oc in 0 until outC) {
                    var sum = bias?.get(oc) ?: 0f
                    val fBase = oc * inC
                    for (ic in 0 until inC) {
                        sum += input[inBase + ic] * filter[fBase + ic]
                    }
                    out[outBase + oc] = applyActivation(sum, activation)
                }
            }
            return out
        }

        for (oy in 0 until outH) {
            val iyOrigin = oy * strideH - padTop
            for (ox in 0 until outW) {
                val ixOrigin = ox * strideW - padLeft
                val outBase = (oy * outW + ox) * outC
                for (oc in 0 until outC) {
                    var sum = bias?.get(oc) ?: 0f
                    val fBaseO = oc * filterStrideO
                    for (ky in 0 until kH) {
                        val iy = iyOrigin + ky
                        if (iy < 0 || iy >= inH) continue
                        val fBaseKy = fBaseO + ky * kW * inC
                        for (kx in 0 until kW) {
                            val ix = ixOrigin + kx
                            if (ix < 0 || ix >= inW) continue
                            val inBase = (iy * inW + ix) * inC
                            val fBase = fBaseKy + kx * inC
                            for (ic in 0 until inC) {
                                sum += input[inBase + ic] * filter[fBase + ic]
                            }
                        }
                    }
                    out[outBase + oc] = applyActivation(sum, activation)
                }
            }
        }
        return out
    }

    private fun runDepthwiseConv2D(
        input: FloatArray,
        inH: Int,
        inW: Int,
        inC: Int,
        filter: FloatArray,
        kH: Int,
        kW: Int,
        outC: Int,
        bias: FloatArray?,
        outH: Int,
        outW: Int,
        paddingSame: Boolean,
        strideH: Int,
        strideW: Int,
        depthMultiplier: Int,
        activation: Int,
    ): FloatArray {
        val dm = if (depthMultiplier > 0) depthMultiplier else (outC / inC).coerceAtLeast(1)
        val padTop = if (paddingSame) max((outH - 1) * strideH + kH - inH, 0) / 2 else 0
        val padLeft = if (paddingSame) max((outW - 1) * strideW + kW - inW, 0) / 2 else 0
        val out = FloatArray(outH * outW * outC)

        for (oy in 0 until outH) {
            val iyOrigin = oy * strideH - padTop
            for (ox in 0 until outW) {
                val ixOrigin = ox * strideW - padLeft
                val outBase = (oy * outW + ox) * outC
                for (ic in 0 until inC) {
                    for (m in 0 until dm) {
                        val oc = ic * dm + m
                        var sum = bias?.get(oc) ?: 0f
                        for (ky in 0 until kH) {
                            val iy = iyOrigin + ky
                            if (iy < 0 || iy >= inH) continue
                            val fRow = ky * kW * outC
                            for (kx in 0 until kW) {
                                val ix = ixOrigin + kx
                                if (ix < 0 || ix >= inW) continue
                                sum += input[(iy * inW + ix) * inC + ic] * filter[fRow + kx * outC + oc]
                            }
                        }
                        out[outBase + oc] = applyActivation(sum, activation)
                    }
                }
            }
        }
        return out
    }

    private fun runMaxPool2D(
        input: FloatArray,
        inH: Int,
        inW: Int,
        channels: Int,
        outH: Int,
        outW: Int,
        kH: Int,
        kW: Int,
        strideH: Int,
        strideW: Int,
        paddingSame: Boolean,
        activation: Int,
    ): FloatArray {
        val padTop = if (paddingSame) max((outH - 1) * strideH + kH - inH, 0) / 2 else 0
        val padLeft = if (paddingSame) max((outW - 1) * strideW + kW - inW, 0) / 2 else 0
        val out = FloatArray(outH * outW * channels)

        for (oy in 0 until outH) {
            val iyStart = max(0, oy * strideH - padTop)
            val iyEnd = min(inH, oy * strideH - padTop + kH)
            for (ox in 0 until outW) {
                val ixStart = max(0, ox * strideW - padLeft)
                val ixEnd = min(inW, ox * strideW - padLeft + kW)
                val outBase = (oy * outW + ox) * channels
                for (c in 0 until channels) {
                    var best = Float.NEGATIVE_INFINITY
                    for (iy in iyStart until iyEnd) {
                        for (ix in ixStart until ixEnd) {
                            val v = input[(iy * inW + ix) * channels + c]
                            if (v > best) best = v
                        }
                    }
                    out[outBase + c] = applyActivation(best, activation)
                }
            }
        }
        return out
    }

    private fun runMeanNHWC(input: FloatArray, inShape: IntArray, axes: IntArray): FloatArray {
        require(inShape.size == 4 && axes.toSet() == setOf(1, 2)) {
            "Unsupported MEAN shape=${inShape.contentToString()} axes=${axes.contentToString()}"
        }
        val h = inShape[1]
        val w = inShape[2]
        val c = inShape[3]
        val spatial = h * w
        val out = FloatArray(c)
        for (s in 0 until spatial) {
            val base = s * c
            for (ch in 0 until c) {
                out[ch] += input[base + ch]
            }
        }
        val inv = 1f / spatial.toFloat().coerceAtLeast(1f)
        for (ch in 0 until c) {
            out[ch] *= inv
        }
        return out
    }

    private fun runFullyConnected(
        input: FloatArray,
        weights: FloatArray,
        bias: FloatArray?,
        outDim: Int,
        inDim: Int,
        activation: Int,
    ): FloatArray {
        val out = FloatArray(outDim)
        for (o in 0 until outDim) {
            var sum = bias?.get(o) ?: 0f
            val wBase = o * inDim
            for (i in 0 until inDim) {
                sum += input[i] * weights[wBase + i]
            }
            out[o] = applyActivation(sum, activation)
        }
        return out
    }

    private fun runSoftmax(input: FloatArray, beta: Float): FloatArray {
        val out = FloatArray(input.size)
        var maxVal = Float.NEGATIVE_INFINITY
        for (v in input) {
            if (v > maxVal) maxVal = v
        }
        var sum = 0.0
        for (i in input.indices) {
            val e = exp(((input[i] - maxVal) * beta).toDouble())
            out[i] = e.toFloat()
            sum += e
        }
        val inv = if (sum > 0.0) (1.0 / sum).toFloat() else 0f
        for (i in out.indices) {
            out[i] *= inv
        }
        return out
    }

    private fun applyActivation(v: Float, activation: Int): Float = when (activation) {
        ACT_RELU -> max(0f, v)
        ACT_RELU6 -> v.coerceIn(0f, 6f)
        else -> v
    }

    companion object {
        private const val OP_CONV_2D = 3
        private const val OP_DEPTHWISE_CONV_2D = 4
        private const val OP_DEQUANTIZE = 6
        private const val OP_FULLY_CONNECTED = 9
        private const val OP_MAX_POOL_2D = 17
        private const val OP_RESHAPE = 22
        private const val OP_SOFTMAX = 25
        private const val OP_MEAN = 40

        private const val TENSOR_FLOAT32 = 0
        private const val TENSOR_FLOAT16 = 1
        private const val TENSOR_INT32 = 2

        private const val ACT_NONE = 0
        private const val ACT_RELU = 1
        private const val ACT_RELU6 = 3

        fun load(modelBytes: ByteArray): DesktopTfliteRunner {
            require(modelBytes.size >= 8) { "TFLite model is truncated (${modelBytes.size} bytes)" }
            val fb = FlatBuf(ByteBuffer.wrap(modelBytes).order(ByteOrder.LITTLE_ENDIAN))
            val root = fb.int32(0)
            val magic = String(modelBytes, 4, 4, Charsets.US_ASCII)
            require(magic == "TFL3") { "Not a TFLite v3 model (magic=$magic)" }

            // Parse operator_codes (field 1)
            val opCodesVec = fb.fieldVector(root, 1)
            val opCodes = IntArray(opCodesVec.length) { i ->
                val tbl = fb.tableAt(opCodesVec, i)
                val modern = fb.fieldInt32(tbl, 3, 0)
                if (modern != 0) modern else (fb.fieldByte(tbl, 0, 0).toInt() and 0xFF)
            }

            // Parse buffers (field 4)
            val buffersVec = fb.fieldVector(root, 4)
            val rawBuffers = Array<ByteArray?>(buffersVec.length) { i ->
                val tbl = fb.tableAt(buffersVec, i)
                val dataVec = fb.fieldVector(tbl, 0)
                if (dataVec.length <= 0) null else fb.bytesAt(dataVec)
            }

            // Parse subgraph 0 (field 2)
            val subgraphsVec = fb.fieldVector(root, 2)
            require(subgraphsVec.length >= 1) { "TFLite model has no subgraphs" }
            val sg = fb.tableAt(subgraphsVec, 0)

            // Parse tensors (field 0)
            val tensorsVec = fb.fieldVector(sg, 0)
            val tensorCount = tensorsVec.length
            val tensorShapes = Array(tensorCount) { IntArray(0) }
            val tensorTypes = IntArray(tensorCount)
            val constFloat = mutableMapOf<Int, FloatArray>()
            val constInt = mutableMapOf<Int, IntArray>()

            for (i in 0 until tensorCount) {
                val t = fb.tableAt(tensorsVec, i)
                val shapeVec = fb.fieldVector(t, 0)
                tensorShapes[i] = IntArray(shapeVec.length) { k -> fb.int32(shapeVec.dataPos + k * 4) }
                val type = fb.fieldByte(t, 1, 0).toInt() and 0xFF
                tensorTypes[i] = type
                val bufIdx = fb.fieldInt32(t, 2, 0)
                val raw = rawBuffers.getOrNull(bufIdx)
                if (raw != null && raw.isNotEmpty()) {
                    when (type) {
                        TENSOR_FLOAT32 -> constFloat[i] = decodeFloat32Array(raw)
                        TENSOR_FLOAT16 -> constFloat[i] = decodeFloat16Array(raw)
                        TENSOR_INT32 -> constInt[i] = decodeInt32Array(raw)
                    }
                }
            }

            val inputsVec = fb.fieldVector(sg, 1)
            val outputsVec = fb.fieldVector(sg, 2)
            val inputTensorIndex = fb.int32(inputsVec.dataPos)
            val outputTensorIndex = fb.int32(outputsVec.dataPos)

            // Parse operators (field 3); fold constant DEQUANTIZE ops once at load time.
            val opsVec = fb.fieldVector(sg, 3)
            val nodes = mutableListOf<OpNode>()
            for (i in 0 until opsVec.length) {
                val op = fb.tableAt(opsVec, i)
                val opCodeIndex = fb.fieldInt32(op, 0, 0)
                val builtin = opCodes[opCodeIndex]
                val inVec = fb.fieldVector(op, 1)
                val outVec = fb.fieldVector(op, 2)
                val ins = IntArray(inVec.length) { k -> fb.int32(inVec.dataPos + k * 4) }
                val outs = IntArray(outVec.length) { k -> fb.int32(outVec.dataPos + k * 4) }
                val opts = fb.fieldTable(op, 4)

                when (builtin) {
                    OP_DEQUANTIZE -> {
                        val src = constFloat[ins[0]]
                            ?: error("Expected constant FP16 tensor for DEQUANTIZE input ${ins[0]}")
                        constFloat[outs[0]] = src
                    }
                    OP_CONV_2D -> {
                        val paddingSame = fb.fieldByte(opts, 0, 0).toInt() == 0
                        val strideW = fb.fieldInt32(opts, 1, 1)
                        val strideH = fb.fieldInt32(opts, 2, 1)
                        val act = fb.fieldByte(opts, 3, ACT_NONE.toByte()).toInt()
                        nodes.add(
                            OpNode.Conv2D(
                                inputIdx = ins[0],
                                filterIdx = ins[1],
                                biasIdx = if (ins.size > 2) ins[2] else -1,
                                outputIdx = outs[0],
                                paddingSame = paddingSame,
                                strideW = strideW,
                                strideH = strideH,
                                activation = act,
                            ),
                        )
                    }
                    OP_DEPTHWISE_CONV_2D -> {
                        val paddingSame = fb.fieldByte(opts, 0, 0).toInt() == 0
                        val strideW = fb.fieldInt32(opts, 1, 1)
                        val strideH = fb.fieldInt32(opts, 2, 1)
                        val depthMult = fb.fieldInt32(opts, 3, 1)
                        val act = fb.fieldByte(opts, 4, ACT_NONE.toByte()).toInt()
                        nodes.add(
                            OpNode.DepthwiseConv2D(
                                inputIdx = ins[0],
                                filterIdx = ins[1],
                                biasIdx = if (ins.size > 2) ins[2] else -1,
                                outputIdx = outs[0],
                                paddingSame = paddingSame,
                                strideW = strideW,
                                strideH = strideH,
                                depthMultiplier = depthMult,
                                activation = act,
                            ),
                        )
                    }
                    OP_MAX_POOL_2D -> {
                        val paddingSame = fb.fieldByte(opts, 0, 0).toInt() == 0
                        val strideW = fb.fieldInt32(opts, 1, 1)
                        val strideH = fb.fieldInt32(opts, 2, 1)
                        val filterW = fb.fieldInt32(opts, 3, 2)
                        val filterH = fb.fieldInt32(opts, 4, 2)
                        val act = fb.fieldByte(opts, 5, ACT_NONE.toByte()).toInt()
                        nodes.add(
                            OpNode.MaxPool2D(
                                inputIdx = ins[0],
                                outputIdx = outs[0],
                                paddingSame = paddingSame,
                                strideW = strideW,
                                strideH = strideH,
                                filterW = filterW,
                                filterH = filterH,
                                activation = act,
                            ),
                        )
                    }
                    OP_MEAN -> {
                        nodes.add(OpNode.Mean(ins[0], ins[1], outs[0]))
                    }
                    OP_RESHAPE -> {
                        nodes.add(OpNode.Reshape(ins[0], outs[0]))
                    }
                    OP_FULLY_CONNECTED -> {
                        val act = fb.fieldByte(opts, 0, ACT_NONE.toByte()).toInt()
                        nodes.add(
                            OpNode.FullyConnected(
                                inputIdx = ins[0],
                                weightsIdx = ins[1],
                                biasIdx = if (ins.size > 2) ins[2] else -1,
                                outputIdx = outs[0],
                                activation = act,
                            ),
                        )
                    }
                    OP_SOFTMAX -> {
                        val beta = fb.fieldFloat32(opts, 0, 1.0f)
                        nodes.add(OpNode.Softmax(ins[0], outs[0], beta))
                    }
                    else -> error("Unsupported TFLite builtin opcode $builtin in music_symbols.tflite")
                }
            }

            return DesktopTfliteRunner(
                inputTensorIndex = inputTensorIndex,
                outputTensorIndex = outputTensorIndex,
                tensorCount = tensorCount,
                tensorShapes = tensorShapes,
                constantFloatTensors = constFloat,
                constantIntTensors = constInt,
                ops = nodes,
            )
        }

        private fun decodeFloat32Array(bytes: ByteArray): FloatArray {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(bytes.size / 4) { bb.float }
        }

        private fun decodeInt32Array(bytes: ByteArray): IntArray {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return IntArray(bytes.size / 4) { bb.int }
        }

        private fun decodeFloat16Array(bytes: ByteArray): FloatArray {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return FloatArray(bytes.size / 2) { halfToFloat(bb.short.toInt() and 0xFFFF) }
        }

        /** IEEE 754 binary16 -> binary32 conversion. */
        internal fun halfToFloat(h: Int): Float {
            val sign = (h ushr 15) and 0x1
            val exp = (h ushr 10) and 0x1F
            val mant = h and 0x3FF
            val bits = when (exp) {
                0 -> {
                    if (mant == 0) {
                        sign shl 31
                    } else {
                        var m = mant
                        var e = -14
                        while ((m and 0x400) == 0) {
                            m = m shl 1
                            e--
                        }
                        m = m and 0x3FF
                        (sign shl 31) or ((e + 127) shl 23) or (m shl 13)
                    }
                }
                31 -> (sign shl 31) or (0xFF shl 23) or (mant shl 13)
                else -> (sign shl 31) or ((exp - 15 + 127) shl 23) or (mant shl 13)
            }
            return java.lang.Float.intBitsToFloat(bits)
        }
    }
}

private data class FbVector(val dataPos: Int, val length: Int)

private class FlatBuf(private val buf: ByteBuffer) {
    fun int32(pos: Int): Int = buf.getInt(pos)

    private fun fieldOffset(tablePos: Int, fieldIndex: Int): Int {
        if (tablePos <= 0) return 0
        val vtable = tablePos - buf.getInt(tablePos)
        val vtableLen = buf.getShort(vtable).toInt() and 0xFFFF
        val entryPos = 4 + fieldIndex * 2
        if (entryPos >= vtableLen) return 0
        val rel = buf.getShort(vtable + entryPos).toInt() and 0xFFFF
        return if (rel == 0) 0 else tablePos + rel
    }

    fun fieldByte(tablePos: Int, fieldIndex: Int, default: Byte): Byte {
        val off = fieldOffset(tablePos, fieldIndex)
        return if (off == 0) default else buf.get(off)
    }

    fun fieldInt32(tablePos: Int, fieldIndex: Int, default: Int): Int {
        val off = fieldOffset(tablePos, fieldIndex)
        return if (off == 0) default else buf.getInt(off)
    }

    fun fieldFloat32(tablePos: Int, fieldIndex: Int, default: Float): Float {
        val off = fieldOffset(tablePos, fieldIndex)
        return if (off == 0) default else buf.getFloat(off)
    }

    fun fieldTable(tablePos: Int, fieldIndex: Int): Int {
        val off = fieldOffset(tablePos, fieldIndex)
        return if (off == 0) 0 else off + buf.getInt(off)
    }

    fun fieldVector(tablePos: Int, fieldIndex: Int): FbVector {
        val off = fieldOffset(tablePos, fieldIndex)
        if (off == 0) return FbVector(0, 0)
        val vecStart = off + buf.getInt(off)
        val len = buf.getInt(vecStart)
        return FbVector(vecStart + 4, len)
    }

    fun tableAt(vec: FbVector, index: Int): Int {
        val elemOff = vec.dataPos + index * 4
        return elemOff + buf.getInt(elemOff)
    }

    fun bytesAt(vec: FbVector): ByteArray {
        require(vec.length >= 0 && vec.dataPos >= 0 && vec.dataPos.toLong() + vec.length.toLong() <= buf.limit().toLong()) {
            "Corrupt FlatBuffer vector bounds (pos=${vec.dataPos}, len=${vec.length}, limit=${buf.limit()})"
        }
        val out = ByteArray(vec.length)
        val dup = buf.duplicate()
        dup.position(vec.dataPos)
        dup.get(out)
        return out
    }
}
