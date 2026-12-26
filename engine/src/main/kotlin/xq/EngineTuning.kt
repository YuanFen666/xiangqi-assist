package xq

/**
 * Pikafish 每个引擎实例的线程/置换表配置。
 *
 * 真机 PHP110（8 核：4×1.8G 小核 + 3×2.85G 大核 + 1×3.05G 超大核）对照：
 * 同一个真实中局、相同 256MB 哈希、10 秒上限，正式搜索从 6 线程降到 4 线程后，
 * 10 个局面的 SmartSearch 稳定收敛全部完成，中位收敛时间约 2.4~2.5 秒；
 * 6 线程两次分别中位 4.0/4.8 秒，8 线程还出现 3 个局面 10 秒未到 d18。
 * 原因是大核数量有限，给引擎塞进小核会拖慢各线程锁步的迭代加深。
 * 这里把槽位策略做成纯 Kotlin，便于 JVM 单测；真正参数设置仍在 PikafishHost。
 */
object EngineTuning {
    data class Slot(val threads: Int, val hashMb: Int)

    /** [index] = 0 是正式搜索/求招/算分；1、2 是后台预判。 */
    fun slot(cores: Int, index: Int): Slot {
        val official = index == 0
        val threads = if (official) {
            when {
                cores >= 6 -> 4
                cores >= 4 -> 2
                else -> 1
            }
        } else {
            when {
                cores >= 8 -> 2
                cores >= 4 -> 1
                else -> 1
            }
        }
        val hash = if (official) {
            when {
                cores >= 8 -> 256
                cores >= 4 -> 64
                else -> 32
            }
        } else {
            32
        }
        return Slot(threads, hash)
    }
}
