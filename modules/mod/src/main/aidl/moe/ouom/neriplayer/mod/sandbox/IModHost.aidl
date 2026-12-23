package moe.ouom.neriplayer.mod.sandbox;

/**
 * 每个模组各拿一个实例，主进程靠 Binder 对象本身认定调用者是谁，不相信消息里自报的身份
 *
 * 刻意不用 oneway：脚本线程必须等主进程收下才能继续，刷消息只会拖慢它自己，
 * 挤不满主进程的 Binder 缓冲区
 */
interface IModHost {
    void message(String method, String payload, boolean more);
    void fault(int failure, String message);
}
