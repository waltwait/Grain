package tw.luma.camera.storage

/** Where a saved photo goes. Edits live apart from camera shots and always keep a copy of the original. */
enum class SaveTarget(val relativePath: String, val prefix: String, val alwaysSaveOriginal: Boolean) {
    CAMERA("Pictures/Grain", "GRAIN_", false),
    EDIT("Pictures/Grain Edits", "GRAIN_EDIT_", true);

    /** MediaStore stores RELATIVE_PATH with a trailing slash. */
    val queryPath: String get() = "$relativePath/"
}

/** A photo and its original copy are paired only by sharing one base file name; the original keeps its own extension. */
object PhotoNames {
    private const val ORIGINAL_SUFFIX = "_original"
    private const val EDITED_EXTENSION = ".jpg"

    /** Output number [index] of one photo: the first keeps the plain name, further filters get -2, -3, … */
    fun edited(target: SaveTarget, time: String, index: Int = 1): String =
        target.prefix + time + (if (index > 1) "-$index" else "") + EDITED_EXTENSION

    fun original(target: SaveTarget, time: String, extension: String = "jpg"): String =
        target.prefix + time + ORIGINAL_SUFFIX + "." + extension

    private val originalName = Regex("""${ORIGINAL_SUFFIX}( \(\d+\))?$""")

    /** Also true for an original MediaStore renamed to "…_original (1)", so a stray duplicate never shows up as an edit. */
    fun isOriginal(name: String): Boolean = originalName.containsMatchIn(name.substringBeforeLast('.'))

    private val outputNumber = Regex("-\\d+$")

    /** A RAW photo whose development kept failing is saved under the plain photo name, so the gallery lists it. */
    fun rawOnly(time: String): String = SaveTarget.CAMERA.prefix + time + ".dng"

    /** The DNG original a camera photo named [displayName] has when it was developed from RAW; null for anything but a photo. */
    fun rawOriginalName(displayName: String): String? = originalBase(displayName)?.plus(".dng")

    /** The first photo developed from the DNG original named [originalName]; null for any other name. */
    fun photoOfRawOriginal(originalName: String): String? {
        val base = originalName.takeIf { it.endsWith("$ORIGINAL_SUFFIX.dng", ignoreCase = true) }?.dropLast(ORIGINAL_SUFFIX.length + 4)
        return base?.plus(EDITED_EXTENSION)
    }

    /** A DNG Grain wrote (an original, or a RAW photo kept undeveloped), which Grain develops itself. Other DNGs open as ordinary photos. */
    fun isGrainRaw(displayName: String): Boolean =
        displayName.startsWith(SaveTarget.CAMERA.prefix) && displayName.endsWith(".dng", ignoreCase = true)

    /**
     * The original's file name without extension for an edited photo's name, or null when [editedName] is not an edited photo.
     * Every output of one photo (… .jpg, …-2.jpg, …-3.jpg) shares the same original.
     */
    fun originalBase(editedName: String): String? =
        if (!editedName.endsWith(EDITED_EXTENSION) || isOriginal(editedName)) null
        else editedName.removeSuffix(EDITED_EXTENSION).replace(outputNumber, "") + ORIGINAL_SUFFIX
}
