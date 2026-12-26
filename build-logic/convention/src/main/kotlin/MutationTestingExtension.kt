import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

/** 只对纯逻辑包做变异测试，依赖安卓环境的代码跑得慢，结果也不稳定 */
interface MutationTestingExtension {
    /** 要改动的正式代码，写成带通配符的类名 */
    val targetClasses: ListProperty<String>

    /** 被测试发现的改动至少要占多少，低于它时任务失败，单位是百分比 */
    val minimumDetected: Property<Int>
}
