package io.lawallet.wallet.testing

import android.nfc.Tag
import android.os.Bundle
import android.os.Parcel

/** The [Tag] Android hands over with a tap. It has no public constructor, so this writes the parcel it is read from. */
fun fakeTag(uid: ByteArray = byteArrayOf(4, 1, 2, 3)): Tag {
    val p = Parcel.obtain()
    try {
        p.writeInt(uid.size); p.writeByteArray(uid)
        p.writeInt(0); p.writeIntArray(IntArray(0)) // no technologies
        p.writeTypedArray(emptyArray<Bundle>(), 0)
        p.writeInt(1) // service handle
        // A cookie, then "mock" = 1 so no NFC service binder follows. Versions without the cookie read its first half
        // (also a 1) as "mock".
        p.writeLong((1L shl 32) or 1L); p.writeInt(1)
        p.setDataPosition(0)
        return Tag.CREATOR.createFromParcel(p)
    } finally { p.recycle() }
}
