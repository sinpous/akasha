package dev.akasha.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.google.protobuf.InvalidProtocolBufferException
import dev.akasha.core.datastore.proto.SettingsStateProto
import java.io.InputStream
import java.io.OutputStream

/** Protocol Buffer serializer used by the settings DataStore. */
object SettingsStateSerializer : Serializer<SettingsStateProto> {
    override val defaultValue: SettingsStateProto = SettingsStateProto.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): SettingsStateProto = try {
        SettingsStateProto.parseFrom(input)
    } catch (exception: InvalidProtocolBufferException) {
        throw CorruptionException("Unable to read Akasha settings", exception)
    }

    override suspend fun writeTo(t: SettingsStateProto, output: OutputStream) {
        t.writeTo(output)
    }
}
