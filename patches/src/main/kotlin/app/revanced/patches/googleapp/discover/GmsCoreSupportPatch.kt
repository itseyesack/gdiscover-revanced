package app.revanced.patches.googleapp.discover

import app.revanced.patcher.extensions.InstructionExtensions.addInstructions
import app.revanced.patcher.extensions.InstructionExtensions.instructions
import app.revanced.patcher.extensions.InstructionExtensions.replaceInstruction
import app.revanced.patcher.fingerprint
import app.revanced.patcher.patch.PatchException
import app.revanced.patcher.patch.booleanOption
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.patch.resourcePatch
import app.revanced.patcher.patch.stringOption
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction31c
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference
import org.w3c.dom.Element
import org.w3c.dom.Node

private const val ORIGINAL_PACKAGE = "com.google.android.googlequicksearchbox"
private const val GOOGLE_APP_SHA1 = "38918a453d07199354f8b19af05ec6562ced5788"

// Shared across manifest & bytecode patches within a single patcher run
private val renamedAuthorities = mutableMapOf<String, String>()
private val renamedPermissions = mutableMapOf<String, String>()

private val gmsVendorGroupIdOption = stringOption(
    key = "gmsCoreVendorGroupId",
    default = "app.revanced",
    values = mapOf(
        "ReVanced GmsCore" to "app.revanced",
        "microG GmsCore (upstream / ROM)" to "com.google",
        "Vanced microG" to "com.mgoogle",
    ),
    title = "GmsCore vendor group ID",
    description = "The vendor group ID of your GmsCore / microG installation (app.revanced for ReVanced GmsCore, com.google for upstream microG GmsCore).",
    required = true,
)

private val targetPackageNameOption = stringOption(
    key = "packageName",
    default = "app.revanced.android.googlequicksearchbox",
    title = "Package name",
    description = "Package name for the side-by-side Google Discover provider.",
    required = true,
)

private val discoverOnlyModeOption = booleanOption(
    key = "discoverOnly",
    default = true,
    title = "Discover-only mode",
    description = "Hides duplicate launcher icons and strips Assistant/Voice/Hotword/Widget components so only the Discover (-1) overlay runs alongside stock Google App.",
    required = true,
)

private val googlePlayServicesAvailableFingerprint = fingerprint {
    accessFlags(AccessFlags.PUBLIC, AccessFlags.STATIC)
    returns("I")
    parameters("Landroid/content/Context;", "I")
    strings(
        "GooglePlayServicesUtil",
        "requires Google Play services, but their signature is invalid.",
    )
}

private val googleSignatureVerifierPackageInfoFingerprint = fingerprint {
    accessFlags(AccessFlags.PUBLIC, AccessFlags.STATIC)
    returns("Z")
    parameters("Landroid/content/pm/PackageInfo;", "Z")
    strings(
        "GoogleSignatureVerifier",
        "package info is not set correctly",
    )
}

private val gmsCoreManifestPatch = resourcePatch(
    description = "Rewrites AndroidManifest.xml for side-by-side MicroG / ReVanced GmsCore installation.",
) {
    apply {
        val vendor = gmsVendorGroupIdOption.value!!
        val newPkg = targetPackageNameOption.value!!
        val discoverOnly = discoverOnlyModeOption.value!!
        val gmsPkg = "$vendor.android.gms"

        renamedAuthorities.clear()
        renamedPermissions.clear()

        document("AndroidManifest.xml").use { doc ->
            val manifest = doc.documentElement
            val oldPkg = manifest.getAttribute("package").ifEmpty { ORIGINAL_PACKAGE }

            val application = manifest.firstChildElement("application")
                ?: throw PatchException("Missing <application> in AndroidManifest.xml")

            val isRenamingPackage = newPkg != oldPkg

            // 1. Qualify all relative component class names BEFORE changing manifest package
            if (isRenamingPackage) {
                qualifyNameAttr(application, "android:name", oldPkg)
                for (el in application.childElements()) {
                    qualifyNameAttr(el, "android:name", oldPkg)
                    if (el.tagName == "activity-alias") {
                        qualifyNameAttr(el, "android:targetActivity", oldPkg)
                    }
                }
            }

            // 2. Rename package & app label, drop system-only / SDK-36+ attributes unsupported by patcher's aapt2 framework
            if (isRenamingPackage) {
                manifest.setAttribute("package", newPkg)
            }
            application.removeAttribute("android:requiredForAllUsers")
            application.removeAttribute("android:intentMatchingFlags")
            for (el in application.childElements()) {
                el.removeAttribute("android:intentMatchingFlags")
            }
            val memBudgets = doc.getElementsByTagName("memory-budget")
            for (idx in memBudgets.length - 1 downTo 0) {
                val node = memBudgets.item(idx)
                node.parentNode?.removeChild(node)
            }
            if (discoverOnly) {
                application.setAttribute("android:label", "Google Discover (MicroG)")
            }

            // 3. Collect and rename all declared <permission> names to avoid collision with stock Google App
            if (isRenamingPackage) {
                val permPrefix = "$vendor.gsa."
                for (el in manifest.childElements()) {
                    if (el.tagName == "permission") {
                        val name = el.getAttribute("android:name")
                        if (name.isNotEmpty()) {
                            val newName = if (name.startsWith(oldPkg)) {
                                name.replaceFirst(oldPkg, newPkg)
                            } else {
                                permPrefix + name
                            }
                            renamedPermissions[name] = newName
                            el.setAttribute("android:name", newName)
                        }
                    }
                }

                // Update <uses-permission> and component permission attributes referencing renamed permissions
                for (el in manifest.childElements()) {
                    if (el.tagName == "uses-permission" || el.tagName == "uses-permission-sdk-23") {
                        val name = el.getAttribute("android:name")
                        renamedPermissions[name]?.let { el.setAttribute("android:name", it) }
                    }
                }

                // 4. Rename all <provider> authorities to avoid collision with stock Google App
                for (el in application.childElements()) {
                    for (attr in listOf("android:permission", "android:readPermission", "android:writePermission")) {
                        val v = el.getAttribute(attr)
                        if (v.isNotEmpty()) {
                            renamedPermissions[v]?.let { el.setAttribute(attr, it) }
                        }
                    }
                    if (el.tagName == "provider") {
                        val rawAuth = el.getAttribute("android:authorities")
                        if (rawAuth.isNotEmpty()) {
                            val mapped = rawAuth.split(";").joinToString(";") { auth ->
                                val newAuth = if (auth.startsWith(oldPkg)) {
                                    auth.replaceFirst(oldPkg, newPkg)
                                } else {
                                    "$vendor.gsa.$auth"
                                }
                                renamedAuthorities[auth] = newAuth
                                newAuth
                            }
                            el.setAttribute("android:authorities", mapped)
                        }
                    }
                }
            }

            // 5. Ensure <queries> includes GmsCore package
            val queriesEl = manifest.firstChildElement("queries") ?: doc.createElement("queries").also {
                manifest.insertBefore(it, application)
            }
            val hasGmsQuery = queriesEl.childElements().any {
                it.tagName == "package" && it.getAttribute("android:name") == gmsPkg
            }
            if (!hasGmsQuery) {
                val pkgEl = doc.createElement("package")
                pkgEl.setAttribute("android:name", gmsPkg)
                queriesEl.appendChild(pkgEl)
            }

            // 6. Add GmsCore / microG spoofing <meta-data> (used by ReVanced GmsCore & compatible forks)
            if (vendor != "com.google") {
                setOrAddMetaData(doc, application, "$gmsPkg.SPOOFED_PACKAGE_NAME", ORIGINAL_PACKAGE)
                setOrAddMetaData(doc, application, "$gmsPkg.SPOOFED_PACKAGE_SIGNATURE", GOOGLE_APP_SHA1)
                setOrAddMetaData(doc, application, "$vendor.MICROG_PACKAGE_NAME", gmsPkg)
            }

            // 7. In Discover-only mode, strip duplicate launcher icons, widgets, Voice/Assistant/Car/IME services
            if (discoverOnly) {
                val toRemove = mutableListOf<Element>()
                for (el in application.childElements()) {
                    when (el.tagName) {
                        "activity", "activity-alias" -> {
                            // Remove CATEGORY_LAUNCHER and Assistant/Search implicit entrypoints so the
                            // clone never shows duplicate icons or steals Assistant/Search intents from stock Google App
                            val stripActActions = setOf(
                                "android.intent.action.ASSIST",
                                "android.intent.action.VOICE_COMMAND",
                                "android.speech.action.WEB_SEARCH",
                                "android.search.action.GLOBAL_SEARCH",
                                "android.intent.action.SEARCH",
                            )
                            val filters = el.childElements().filter { it.tagName == "intent-filter" }
                            for (filter in filters) {
                                val cats = filter.childElements().filter {
                                    it.tagName == "category" &&
                                        it.getAttribute("android:name") == "android.intent.category.LAUNCHER"
                                }
                                cats.forEach { filter.removeChild(it) }
                                val hasStripAction = filter.childElements().any {
                                    it.tagName == "action" && it.getAttribute("android:name") in stripActActions
                                }
                                if (hasStripAction) {
                                    el.removeChild(filter)
                                }
                            }
                        }
                        "receiver" -> {
                            // Strip AppWidgets so no duplicate Google widgets appear in widget picker
                            val isWidget = el.hasIntentAction("android.appwidget.action.APPWIDGET_UPDATE")
                            if (isWidget) toRemove.add(el)
                        }
                        "service" -> {
                            val stripActions = setOf(
                                "android.service.voice.VoiceInteractionService",
                                "android.speech.RecognitionService",
                                "android.view.InputMethod",
                                "android.telecom.InCallService",
                                "androidx.car.app.CarAppService",
                                "android.service.quicksettings.action.QS_TILE",
                            )
                            if (stripActions.any { el.hasIntentAction(it) }) {
                                toRemove.add(el)
                            }
                        }
                    }
                }
                toRemove.forEach { application.removeChild(it) }
            }
        }

        // 8. Strip Android 17 (SDK 37) attributes/refs unsupported by apktool's bundled SDK 35 framework
        val resDir = get("res", copy = false)
        if (resDir.isDirectory) {
            resDir.listFiles { f -> f.isDirectory && f.name.startsWith("xml") }?.forEach { xmlDir ->
                xmlDir.listFiles { f -> f.isFile && f.name.startsWith("voice_interaction_service") && f.name.endsWith(".xml") }
                    ?.forEach { xmlFile ->
                        val text = xmlFile.readText()
                        val cleaned = text
                            .replace(Regex("""\s+android:usesAssistData="[^"]*""""), "")
                            .replace(Regex("""\s+android:usesAssistScreenshots="[^"]*""""), "")
                            .replace(Regex("""\s+android:usesAssistStructureScreenContent="[^"]*""""), "")
                        if (cleaned != text) {
                            xmlFile.writeText(cleaned)
                        }
                    }
            }
            // In SDK 37 APKs (e.g. 17.83.19), values-v37/*.xml references new android:color/* tokens
            // that are private in apktool's SDK 35 framework unless prefixed with @*android:
            resDir.listFiles { f -> f.isDirectory && (f.name.endsWith("-v36") || f.name.endsWith("-v37")) }?.forEach { dir ->
                dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }?.forEach { xmlFile ->
                    val text = xmlFile.readText()
                    val fixed = text.replace("@android:color/", "@*android:color/")
                    if (fixed != text) {
                        xmlFile.writeText(fixed)
                    }
                }
            }
        }
    }
}

@Suppress("unused")
val gmsCoreSupportPatch = bytecodePatch(
    name = "GmsCore support",
    description = "Allows Google App to run side-by-side with stock Google App using ReVanced GmsCore / MicroG for Discover feed authentication.",
) {
    compatibleWith(ORIGINAL_PACKAGE)
    dependsOn(gmsCoreManifestPatch)

    gmsVendorGroupIdOption()
    targetPackageNameOption()
    discoverOnlyModeOption()

    apply {
        val vendor = gmsVendorGroupIdOption.value!!
        val newPkg = targetPackageNameOption.value!!
        val gmsPkg = "$vendor.android.gms"

        // 1. Exact string constant rewrite table for GmsCore / MicroG + renamed provider authorities & permissions
        val stringReplacements = linkedMapOf(
            "com.google" to vendor,
            "com.google.android.gms" to gmsPkg,
            "com.google.android.gms.auth.accounts" to "$gmsPkg.auth.accounts",
            "com.google.android.gms.phenotype" to "$gmsPkg.phenotype",
            "content://com.google.android.gms.phenotype/" to "content://$gmsPkg.phenotype/",
            "com.google.android.gms.phenotype.service.START" to "$gmsPkg.phenotype.service.START",
            "com.google.android.gms.fonts" to "$gmsPkg.fonts",
            "com.google.android.gms.fonts.service.START" to "$gmsPkg.fonts.service.START",
            "content://com.google.android.gsf.gservices" to "content://$vendor.android.gsf.gservices",
            "content://com.google.android.gsf.gservices/prefix" to "content://$vendor.android.gsf.gservices/prefix",
            "com.google.android.c2dm.permission.SEND" to "$vendor.android.c2dm.permission.SEND",
            "com.google.android.c2dm.permission.RECEIVE" to "$vendor.android.c2dm.permission.RECEIVE",
        )
        // Also rewrite renamed provider authorities & permissions referenced in code
        for ((oldAuth, newAuth) in renamedAuthorities) {
            stringReplacements[oldAuth] = newAuth
            stringReplacements["content://$oldAuth"] = "content://$newAuth"
            stringReplacements["content://$oldAuth/"] = "content://$newAuth/"
        }
        for ((oldPerm, newPerm) in renamedPermissions) {
            stringReplacements[oldPerm] = newPerm
        }

        // Also rewrite hardcoded multiprocess names (e.g. com.google.android.googlequicksearchbox:googleapp, :search, ...)
        // AND track their Java String.hashCode() so switch/if hashCode checks (like SatinMultiprocessRoot's gfxv.fk) stay valid!
        val procHashReplacements = mutableMapOf<Int, Int>()
        if (newPkg != ORIGINAL_PACKAGE) {
            val procPrefix = "$ORIGINAL_PACKAGE:"
            for (str in classDefs.methodsByString.keys) {
                if (str.startsWith(procPrefix)) {
                    val replaced = newPkg + str.substring(ORIGINAL_PACKAGE.length)
                    stringReplacements[str] = replaced
                    procHashReplacements[str.hashCode()] = replaced.hashCode()
                }
            }
        }
        // Drop no-op replacements (e.g. when gmsCoreVendorGroupId == "com.google" for upstream microG)
        stringReplacements.entries.removeAll { it.key == it.value }

        // Fast O(1) lookup via methodsByString instead of scanning every instruction of all 13 DEX files!
        val methodsByString = classDefs.methodsByString
        val methodsToPatch = linkedMapOf<String, MutableSet<String>>() // classType -> method keys

        for (oldStr in stringReplacements.keys) {
            val methods = methodsByString[oldStr] ?: continue
            for (m in methods) {
                val key = "${m.name}(${m.parameterTypes.joinToString("")})${m.returnType}"
                methodsToPatch.getOrPut(m.definingClass) { linkedSetOf() }.add(key)
            }
        }

        for ((classType, methodKeys) in methodsToPatch) {
            val classDef = classDefs[classType] ?: continue
            val mutableClass = proxy(classDef).mutableClass
            for (method in mutableClass.methods) {
                val key = "${method.name}(${method.parameterTypes.joinToString("")})${method.returnType}"
                if (key !in methodKeys) continue
                val insns = method.instructions
                for (i in insns.indices) {
                    val insn = insns[i]
                    when (insn.opcode) {
                        Opcode.CONST_STRING, Opcode.CONST_STRING_JUMBO -> {
                            val ref = (insn as ReferenceInstruction).reference as? StringReference ?: continue
                            val replacement = stringReplacements[ref.string] ?: continue
                            val reg = (insn as OneRegisterInstruction).registerA
                            val newInsn = if (insn.opcode == Opcode.CONST_STRING_JUMBO) {
                                BuilderInstruction31c(Opcode.CONST_STRING_JUMBO, reg, ImmutableStringReference(replacement))
                            } else {
                                BuilderInstruction21c(Opcode.CONST_STRING, reg, ImmutableStringReference(replacement))
                            }
                            method.replaceInstruction(i, newInsn)
                        }
                        Opcode.CONST -> {
                            val litInsn = insn as? com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction ?: continue
                            val newHash = procHashReplacements[litInsn.narrowLiteral] ?: continue
                            val reg = (insn as OneRegisterInstruction).registerA
                            method.replaceInstruction(
                                i,
                                com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction31i(Opcode.CONST, reg, newHash),
                            )
                        }
                        else -> Unit
                    }
                }
            }
        }

        // Also rewrite any static final String field initializers matching stringReplacements
        for (classDef in classDefs.toList()) {
            val hasMatch = classDef.staticFields.any { f ->
                val v = (f.initialValue as? StringEncodedValue)?.value
                v != null && v in stringReplacements
            }
            if (!hasMatch) continue
            val mutableClass = proxy(classDef).mutableClass
            for (field in mutableClass.staticFields) {
                val oldVal = (field.initialValue as? StringEncodedValue)?.value ?: continue
                val newVal = stringReplacements[oldVal] ?: continue
                field.initialValue =
                    app.revanced.com.android.tools.smali.dexlib2.iface.value.MutableStringEncodedValue(
                        com.android.tools.smali.dexlib2.immutable.value.ImmutableStringEncodedValue(newVal)
                    )
            }
        }

        // 2. Bypass GooglePlayServicesUtilLight.isGooglePlayServicesAvailable(Context, int) -> return 0 (SUCCESS)
        googlePlayServicesAvailableFingerprint.methodOrNull?.let { method ->
            method.addInstructions(
                0,
                """
                const/4 v0, 0x0
                return v0
                """.trimIndent(),
            )
        } ?: throw PatchException("Failed to match GooglePlayServicesUtilLight.isGooglePlayServicesAvailable")

        // 3. Bypass GoogleSignatureVerifier checks (accept GmsCore signature)
        val gsvImmutableMethod = methodsByString["package info is not set correctly"]
            ?.firstOrNull { m ->
                m.returnType == "Z" &&
                    m.parameterTypes == listOf("Landroid/content/pm/PackageInfo;", "Z")
            } ?: throw PatchException("Failed to match GoogleSignatureVerifier")
        val gsvClassDef = classDefs[gsvImmutableMethod.definingClass]
            ?: throw PatchException("Failed to load GoogleSignatureVerifier class ${gsvImmutableMethod.definingClass}")
        val gsvMutableClass = proxy(gsvClassDef).mutableClass
        for (m in gsvMutableClass.methods) {
            if (m.returnType == "Z" && (
                    m.parameterTypes == listOf("Landroid/content/pm/PackageInfo;", "Z") ||
                        m.parameterTypes == listOf("Ljava/lang/String;") ||
                        m.parameterTypes == listOf("I")
                    )
            ) {
                m.addInstructions(
                    0,
                    """
                    const/4 v0, 0x1
                    return v0
                    """.trimIndent(),
                )
            }
        }

        // 4. Disable GMS Compliance kill-switch ("Checking for device compliance...") which
        // otherwise disables all 193 services/receivers/providers 1 second after startup.
        val complianceMethods = methodsByString["Checking for device compliance..."].orEmpty()
        for (orig in complianceMethods) {
            if (orig.returnType != "V") continue
            val cDef = classDefs[orig.definingClass] ?: continue
            val mClass = proxy(cDef).mutableClass
            val m = mClass.methods.firstOrNull {
                it.name == orig.name && it.parameterTypes == orig.parameterTypes && it.returnType == "V"
            } ?: continue
            m.addInstructions(0, "return-void")
        }
    }
}

private fun qualifyNameAttr(el: Element, attr: String, pkg: String) {
    val name = el.getAttribute(attr)
    if (name.isEmpty()) return
    when {
        name.startsWith(".") -> el.setAttribute(attr, pkg + name)
        !name.contains(".") -> el.setAttribute(attr, "$pkg.$name")
    }
}

private fun setOrAddMetaData(doc: org.w3c.dom.Document, app: Element, name: String, value: String) {
    val existing = app.childElements().firstOrNull {
        it.tagName == "meta-data" && it.getAttribute("android:name") == name
    }
    if (existing != null) {
        existing.setAttribute("android:value", value)
    } else {
        val el = doc.createElement("meta-data")
        el.setAttribute("android:name", name)
        el.setAttribute("android:value", value)
        app.appendChild(el)
    }
}

private fun Element.firstChildElement(tag: String): Element? =
    childElements().firstOrNull { it.tagName == tag }

private fun Element.childElements(): List<Element> {
    val list = mutableListOf<Element>()
    var n: Node? = firstChild
    while (n != null) {
        if (n is Element) list.add(n)
        n = n.nextSibling
    }
    return list
}

private fun Element.hasIntentAction(action: String): Boolean =
    childElements().any { filter ->
        filter.tagName == "intent-filter" && filter.childElements().any {
            it.tagName == "action" && it.getAttribute("android:name") == action
        }
    }
