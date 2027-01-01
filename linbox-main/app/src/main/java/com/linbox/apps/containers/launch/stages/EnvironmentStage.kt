package com.linbox.apps.containers.launch.stages

import com.linbox.apps.containers.launch.PipelineContext
import com.linbox.apps.containers.launch.StageOutcome
import com.linbox.apps.containers.launch.env.EnvLayerInput
import com.linbox.apps.containers.launch.env.WineEnvBuilder

/**
 * 环境装配阶段：WineEnvBuilder 分层装配会话 env（层序即优先级，
 * 用户层恒最后），每层一行决策日志。
 *
 * conf 快照在此算好（probeLine 诊断 + source 共用同一份，conf 只读一遍）。
 */
object EnvironmentStage : com.linbox.apps.containers.launch.LaunchStage {

    override val id = "environment"

    override fun run(ctx: PipelineContext): StageOutcome {
        // conf 快照（环境层与后续阶段共用，免二次读盘）
        ctx.confSnapshot = com.linbox.apps.containers.launch.env.EnvSupport
            .readOptConfs(ctx.resolved.wineDir)

        ctx.envInput = EnvLayerInput(
            container = ctx.container,
            resolved = ctx.resolved,
            argEnvTokens = ctx.argEnvTokens,
            isPrefixSession = ctx.isPrefixSession,
            confSnapshot = ctx.confSnapshot,
            vulkanActivation = ctx.vulkanActivation,
            stamp = { ctx.stamp(it) }
        )

        ctx.stamp("── 环境装配（层序：base → gpu → vulkan-icd → box64 → wine-compat → fex-preset → perf-baseline → dxvk → opt-conf）")
        WineEnvBuilder.assemble(WineEnvBuilder.SESSION_LAYERS, ctx.envInput, ctx.env)
        ctx.stamp("── 环境装配完成（${ctx.env.size} 项；tuning+user 层在前缀阶段尾部应用）")
        return StageOutcome.Continue
    }
}
