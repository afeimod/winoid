package com.linbox.apps.containers.launch.stages

import com.linbox.apps.containers.ContainerAudio
import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launch.env.EnvSupport
import com.linbox.apps.containers.launcher.PulseAudioManager

/**
 * 音频阶段：audio=off → 无声；pulse → 原生守护管理 + PULSE_SERVER；
 * alsa → 桥档（守护同源拉起 + 注册表 Audio=alsa 走 winealsa 经
 * alsa-plugins pulse 桥 → 同一守护 → sles-sink）。
 */
object AudioStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "audio"

    override fun run(ctx: PipelineContext): StageOutcome {
        when (ctx.container.audio) {
            ContainerAudio.OFF -> {
                EnvSupport.applyAudioOff(ctx.env)
                ctx.stamp("音频=关闭")
            }
            ContainerAudio.ALSA -> {
                val server = PulseAudioManager.ensureServer { ctx.stamp(it) }
                ctx.env["PULSE_SERVER"] = server
                ctx.stamp("音频=ALSA→pulse桥($server)（winealsa 经 /etc/asound.conf → alsa-plugins → 守护）")
            }
            else -> {
                val server = PulseAudioManager.ensureServer { ctx.stamp(it) }
                ctx.env["PULSE_SERVER"] = server
                ctx.stamp("音频=PulseAudio($server)")
            }
        }
        return StageOutcome.Continue
    }
}
