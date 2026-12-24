package moe.ouom.neriplayer.mod.sandbox;

import android.os.SharedMemory;
import moe.ouom.neriplayer.mod.sandbox.IModHost;
import moe.ouom.neriplayer.mod.sandbox.ParcelText;

/** oneway：主进程永远不等隔离进程，隔离进程卡死也不会拖住播放器 */
oneway interface IModSandbox {
    /** 正在执行代码的模组记在这块共用的内存里，要在第一次 start 之前给 */
    void watch(in SharedMemory turns);

    /** files 是能互相引用的文件，单个脚本的模组为空。slot 是它在共用内存里的位置 */
    void start(String modId, int slot, in ParcelText boot, in List<ParcelText> scripts, in @nullable ParcelText files, IModHost host);
    void deliver(String modId, String type, in ParcelText payload);
    void stop(String modId);
}
