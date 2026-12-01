import groovy.json.JsonSlurper
import java.io.File
import org.gradle.api.GradleException

// 质量配置按模块拆成目录以减少合并冲突；按文件名顺序合并，与 tools_pub/quality/quality_config.py 保持一致
fun qualityConfigFiles(directory: File): List<File> {
    val files = directory.listFiles { file -> file.isFile && file.extension == "json" }
        ?.sortedBy(File::getName)
        .orEmpty()
    if (files.isEmpty()) {
        throw GradleException("No JSON quality configuration in $directory")
    }
    return files
}

fun readDomainDependencyConfig(directory: File): List<Map<*, *>> =
    qualityConfigFiles(directory).flatMap { file ->
        val part = JsonSlurper().parse(file) as? List<*>
            ?: throw GradleException("$file: expected a JSON list")
        part.map { it as? Map<*, *> ?: throw GradleException("$file: expected domain objects") }
    }

fun readCrapScopeConfig(directory: File): Map<String, List<*>> {
    val keys = listOf("source_patterns", "method_scopes")
    val parts = qualityConfigFiles(directory).map { file ->
        val part = JsonSlurper().parse(file) as? Map<*, *>
        if (part == null || !keys.containsAll(part.keys) || part.values.any { it !is List<*> }) {
            throw GradleException("$file: expected lists under ${keys.joinToString()}")
        }
        part
    }
    return keys.associateWith { key -> parts.flatMap { (it[key] as List<*>?).orEmpty() } }
}
