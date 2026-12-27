package moe.shizuku.api

import android.os.IBinder
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** Parcel wire name and one field required by the MIT Shizuku-API 13 provider. */
@Parcelize
internal class BinderContainer(val binder: IBinder) : Parcelable
