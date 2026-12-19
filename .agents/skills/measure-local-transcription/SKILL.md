---
name: measure-local-transcription
description: 排查哔哩听单本机转写慢、通知栏进度停滞或需要估算剩余时间。通过 ADB 只读采样 ASR2 断点，测量实际音频处理倍速。
---

1. 在已授权的调试手机上确认 TransferService 运行。保持任务运行，避免覆盖安装和暂停。核对 LocalTranscription.transcribe 的保存周期、AudioFiles.ASR_WINDOW_STEP_MS 和 TransferService.update 的通知刷新条件。
2. 在仓库的 Bash 环境中运行下列采样。仅输出手机时间、断点路径和最近的完整记录中的 window 毫秒值。ASR2 的每条记录以换行结束，忽略写入中的末尾。多份文件可能来自暂停的任务，找出持续增加的同一路径。

```bash
source ~/.profile
adb shell run-as com.biliaudio.app sh <<'SH'
for i in $(seq 1 12); do
  date +%s
  for f in files/library/*/*.m4a.asr; do
    [ -f "$f" ] || continue
    printf '%s ' "$f"
    tail -n 2 "$f" | awk '/^\{"window":[0-9]+,.*}$/ {split($0,a,","); sub(/.*:/,"",a[1]); print a[1]}' | tail -1
  done
  sleep 2
done
SH
```

3. 取同一文件的首尾有效采样，倍速等于 window 差值除以 1000 再除以手机时间差秒数。实测 23 秒内断点从 510000 到 969000 毫秒，约 20 倍实时。以文件名中的 cid 对照同目录 source.json 的 pages，取该分 P 的 duration 秒数。剩余秒数粗估为 (duration − 最近 window / 1000) / 倍速。window 是已完成窗口起点，估算包含保存滞后。不要跨任务或在无增量时计算。
4. 当前实现每 17 秒音频推进一窗，通常每三窗保存一次。短时相同读数正常。通知主要按 10% 和 99% 更新，另有任务切换刷新。根据时长和倍速估算相邻通知间隔。采样没有变化时延长观察并检查任务是否已结束或换文件。结合进程线程 CPU、系统温控及省电状态判断。单次采样不能证明版本回退、持续降频或增加线程后的收益。涉及恢复解码请另看 resume-android-aac-window-decode。
