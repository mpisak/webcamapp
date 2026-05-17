package pl.nexus.lancam

import android.os.Parcel
import android.os.Parcelable

data class StreamSettings(
    val resolution: Resolution = Resolution.HD,
    val aspectRatio: AspectRatioMode = AspectRatioMode.RATIO_16_9,
    val rotation: Int = 0,
    val useFrontCamera: Boolean = false,
    val port: Int = 8080,
    val jpegQuality: Int = 75
) : Parcelable {
    constructor(parcel: Parcel) : this(
        Resolution.values()[parcel.readInt()],
        AspectRatioMode.values()[parcel.readInt()],
        parcel.readInt(),
        parcel.readByte() != 0.toByte(),
        parcel.readInt(),
        parcel.readInt()
    )
    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeInt(resolution.ordinal)
        parcel.writeInt(aspectRatio.ordinal)
        parcel.writeInt(rotation)
        parcel.writeByte(if (useFrontCamera) 1 else 0)
        parcel.writeInt(port)
        parcel.writeInt(jpegQuality)
    }
    override fun describeContents() = 0
    companion object CREATOR : Parcelable.Creator<StreamSettings> {
        override fun createFromParcel(p: Parcel) = StreamSettings(p)
        override fun newArray(size: Int) = arrayOfNulls<StreamSettings>(size)
    }
}

enum class Resolution(val label: String, val width: Int, val height: Int) {
    SD ("SD  (640×480)",    640,  480),
    HD ("HD  (1280×720)",  1280,  720),
    FHD("FHD (1920×1080)", 1920, 1080),
    UHD("UHD (3840×2160)", 3840, 2160);
}

enum class AspectRatioMode(val label: String, val widthRatio: Float, val heightRatio: Float) {
    RATIO_1_1  ("1 : 1",   1f, 1f),
    RATIO_16_9 ("16 : 9", 16f, 9f),
    RATIO_9_16 ("9 : 16",  9f, 16f),
    RATIO_4_3  ("4 : 3",   4f, 3f),
    RATIO_3_4  ("3 : 4",   3f, 4f);
}

/** Shared in-process state — Activity reads this when it starts to sync with running Service. */
object StreamState {
    @Volatile var isRunning  = false
    @Volatile var currentFps = 0
}
