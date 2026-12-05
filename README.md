# STT 长句自动换行 (Media3 仓库，基线 2027c5c)

## 症状
屏幕上每句只有一行，长句被截掉一半加省略号，用户说“估计是没有根据
屏幕大小换行”——说对了。

## 根因
`sttAppendLine` 把每句锁死成一行：`setMaxLines(1)` + 省略号 + 固定行高
46dp。长句（五六十字）只显示前半句，剩下的看不到。

## 改动（1 个文件：SpiderMpvPlayerActivity.java）
1. `sttAppendLine`：去掉 `setMaxLines(1)` 和省略号，行高改
   `WRAP_CONTENT`（最短不低于一行高 46dp），长句按屏幕宽度自动换
   2–3 行，短句还是原来间距。
2. `sttScrollToLine`：行高不固定了，滚动改用该行实际位置
   （`getTop()` + `getHeight()`）算，不再用 `idx*行高`。

## 验证
- 补丁在 2027c5c 的全新克隆上 `git apply --check` 通过。
- javac 检查：改动处零报错；其余报错是沙盒缺 Android SDK / Media3 /
  mpv / okhttp / catvod 依赖，旧代码也一样，与本次改动无关。
- 注意：/tmp 在两次对话之间被清过（虚拟机替换），这次是重新拉的
  2027c5c 做的补丁，javac 环境也是重建的。

## 测试
装好后进听书点开 STT：长句会换成两三行完整显示，不再截掉；滚动仍把
当前句送到 42% 高度。
