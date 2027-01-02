package io.github.munkchunk.passportreader.data

import android.os.Parcel
import android.os.Parcelable

/**
 * The MRZ's lines, exactly as DG1 holds them: two, or an identity card's three.
 *
 * Parcelable with only simple strings (safe to pass around).
 */
class MrzData private constructor(
    private val full: String,
    /** Every line, in order. */
    val lines: List<String>,
) : Parcelable {

    constructor(lines: List<String>) : this(lines.joinToString("\n"), lines.toList())

    /** An MRZ of two lines; [full] is kept as given. */
    constructor(full: String, line1: String, line2: String) : this(full, listOf(line1, line2))

    /** Every line, separated by newlines. */
    fun getFull(): String = full

    /** The first line; empty if there is none. */
    fun getLine1(): String = lines.getOrNull(0).orEmpty()

    /** The second line; empty if there is none. */
    fun getLine2(): String = lines.getOrNull(1).orEmpty()

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeString(full)
        dest.writeStringList(lines)
    }

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<MrzData> = object : Parcelable.Creator<MrzData> {
            override fun createFromParcel(p: Parcel): MrzData =
                MrzData(p.readString().orEmpty(), p.createStringArrayList().orEmpty())
            override fun newArray(size: Int): Array<MrzData?> = arrayOfNulls(size)
        }
    }
}
