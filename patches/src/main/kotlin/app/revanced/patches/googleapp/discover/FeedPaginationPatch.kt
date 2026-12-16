package app.revanced.patches.googleapp.discover

import app.revanced.patcher.extensions.InstructionExtensions.addInstruction
import app.revanced.patcher.extensions.InstructionExtensions.instructions
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val GOOGLEAPP_DEVICE_SCOPE = "com.google.android.libraries.search.googleapp.device"

// Enables stable topLevelContentId propagation in Discover data transformations (ccfm.c),
// which Google flipped to true by default in 17.83+ via Phenotype server config. Without
// Phenotype sync in 17.32.x, this flag defaults to false and breaks scroll anchor lookup
// ("Not able to find anchor index, defaulting to first value"), freezing pagination at page 1
// and resetting scroll position when scrolling back up.
private const val FLAG_STABLE_TOP_LEVEL_CONTENT_ID = "45619465"

@Suppress("unused")
val feedPaginationPatch = bytecodePatch(
    name = "Fix Discover feed pagination",
    description = "Enables the Phenotype flag required for Discover scroll-anchor tracking so loading more cards past page 1 completes instead of stalling the spinner or resetting scroll position.",
) {
    compatibleWith("com.google.android.googlequicksearchbox")

    apply {
        var patchedCount = 0
        val methods = classDefs.methodsByString[FLAG_STABLE_TOP_LEVEL_CONTENT_ID].orEmpty()
        val byClass = linkedMapOf<String, MutableSet<String>>()
        for (m in methods) {
            val sig = "${m.name}(${m.parameterTypes.joinToString("")})${m.returnType}"
            byClass.getOrPut(m.definingClass) { linkedSetOf() }.add(sig)
        }

        for ((classType, methodSigs) in byClass) {
            val classDef = classDefs[classType] ?: continue
            val mutableClass = proxy(classDef).mutableClass
            for (method in mutableClass.methods) {
                val sig = "${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
                if (sig !in methodSigs) continue

                val insns = method.instructions
                val insertions = mutableListOf<Pair<Int, Int>>()

                for (i in insns.indices) {
                    if (insns[i].stringOrNull() != FLAG_STABLE_TOP_LEVEL_CONTENT_ID) continue

                    val hasScopeNearby = (maxOf(0, i - 4)..minOf(insns.lastIndex, i + 4)).any { k ->
                        insns[k].stringOrNull() == GOOGLEAPP_DEVICE_SCOPE
                    }
                    if (!hasScopeNearby) continue

                    val scanEnd = minOf(insns.lastIndex, i + 8)
                    for (j in (i + 1)..scanEnd) {
                        val cur = insns[j]
                        if (cur.opcode == Opcode.MOVE_RESULT && j > i + 1) {
                            val prevRef = (insns[j - 1] as? ReferenceInstruction)?.reference as? MethodReference
                            if (prevRef?.returnType == "Z") {
                                val reg = (cur as OneRegisterInstruction).registerA
                                insertions += j to reg
                                break
                            }
                        }
                        if ((cur.opcode == Opcode.CONST_STRING && cur.stringOrNull() != GOOGLEAPP_DEVICE_SCOPE) ||
                            (cur.opcode == Opcode.CONST_STRING_JUMBO && cur.stringOrNull() != GOOGLEAPP_DEVICE_SCOPE) ||
                            cur.opcode == Opcode.RETURN ||
                            cur.opcode == Opcode.RETURN_VOID ||
                            cur.opcode == Opcode.RETURN_OBJECT
                        ) {
                            break
                        }
                    }
                }

                for ((moveIdx, reg) in insertions.asReversed()) {
                    val loadTrue = if (reg < 16) "const/4 v$reg, 0x1" else "const/16 v$reg, 0x1"
                    method.addInstruction(moveIdx + 1, loadTrue)
                    patchedCount++
                }
            }
        }

        if (patchedCount == 0) {
            throw PatchException(
                "Could not locate boolean Phenotype flag lookup for $FLAG_STABLE_TOP_LEVEL_CONTENT_ID",
            )
        }
    }
}

private fun com.android.tools.smali.dexlib2.iface.instruction.Instruction.stringOrNull(): String? {
    if (opcode != Opcode.CONST_STRING && opcode != Opcode.CONST_STRING_JUMBO) return null
    return ((this as? ReferenceInstruction)?.reference as? StringReference)?.string
}
