package moe.ouom.neriplayer.core.download.storage

import android.net.Uri
import moe.ouom.neriplayer.core.download.storage.delete.ManagedDownloadReferenceDeleteExecutor
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageTypedDestructiveBoundaryTest {

    @Test
    fun `destructive executor must not expose raw string and uri delete boundary`() {
        val rawDeleteMethods = ManagedDownloadReferenceDeleteExecutor::class.java
            .declaredMethods
            .filter { method ->
                method.name == "deleteContentReference" &&
                    method.parameterTypes.any { it == String::class.java } &&
                    method.parameterTypes.any { it == Uri::class.java }
            }

        assertTrue(
            "destructive SAF cleanup must receive TrustedManagedRef and a typed result",
            rawDeleteMethods.isEmpty()
        )
    }

    @Test
    fun `reference io must not expose boolean destructive delete result`() {
        val rawBooleanDeletes = Class.forName(
            "moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceIo"
        ).declaredMethods.filter { method ->
            method.name == "deleteContentReference" &&
                method.returnType == Boolean::class.javaPrimitiveType
        }

        assertTrue(
            "provider failure and permission loss must remain typed, not become Boolean false",
            rawBooleanDeletes.isEmpty()
        )
    }
}
