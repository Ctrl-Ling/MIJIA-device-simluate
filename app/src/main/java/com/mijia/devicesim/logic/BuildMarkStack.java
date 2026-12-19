package com.mijia.devicesim.logic;

import java.util.ArrayList;

/**
 * 建卡标记栈：记录「当前这一层建卡是不是在线模拟设备」。
 *
 * <p>存在的理由是米家 601 的控制中心卡片入口 {@code ControlViewHostService#OooO0o0} 会建卡、
 * 并在建卡过程中去拼副标题。模拟设备的 {@code DeviceInfo} 没有云端 {@code mijiaParams}，
 * 短路失效后副标题会被写成「设备离线」，所以要在入口处打个标记、在拼接纯函数那层把
 * 离线参数按成 {@code Boolean.FALSE}。
 *
 * <p>为什么是栈而不是一个布尔：这个入口会嵌套调用自己（{@code createCardRoot$default} 和
 * {@code OooO0o} 各调一次）。用单值时，内层出栈会把外层的标记一起清掉，回到外层后
 * 纯函数那层就不再改参、副标题照样被写成离线。用栈的话出栈只恢复上一层，嵌套不会串。
 *
 * <p>纯 Java、无 Android 依赖，方便在 JVM 单测里直接跑。
 */
public final class BuildMarkStack {

    private final ArrayList<Boolean> stack = new ArrayList<>(4);

    /** 压入本层的判定结果。 */
    public void push(boolean simDevice) {
        stack.add(simDevice);
    }

    /**
     * 弹出本层。空栈时什么都不做 —— 挂点可能因异常漏掉 push，出栈不能因此抛异常。
     */
    public void pop() {
        if (!stack.isEmpty()) {
            stack.remove(stack.size() - 1);
        }
    }

    /** 栈顶是否为「在线模拟设备建卡」。空栈返回 false。 */
    public boolean topIsSimDevice() {
        return !stack.isEmpty() && stack.get(stack.size() - 1);
    }

    public int depth() {
        return stack.size();
    }

    public boolean isEmpty() {
        return stack.isEmpty();
    }
}
