package net.minecraft.client.render;

import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.oit.OitPipelineSet;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;

public final class XclipsenRenderLayers {
	private static final Map<Double, RenderType> XRAY_LINES = new ConcurrentHashMap<>();
	private static final RenderPipeline XRAY_LINE_PIPELINE = registerPipeline(
		RenderPipeline.builder(getSnippet("LINES_SNIPPET"))
			.withLocation("pipeline/xclipsen_xray_line")
			.withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, false))
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
			.build()
	);
	// Blended custom geometry is drawn in the OIT phase when Improved Transparency is enabled, which requires OIT pipelines.
	private static final OitPipelineSet XRAY_LINE_OIT_PIPELINES = registerOitPipelines(
		OitPipelineSet.builder("xclipsen_xray_line", RenderPipeline.builder(getSnippet("OIT_LINES_SNIPPET")))
			.withoutDepthTest()
			.build()
	);
	private static final RenderPipeline XRAY_FILL_PIPELINE = registerPipeline(
		RenderPipeline.builder(getSnippet("DEBUG_FILLED_SNIPPET"))
			.withLocation("pipeline/xclipsen_xray_fill")
			.withDepthStencilState(new DepthStencilState(CompareOp.ALWAYS_PASS, false))
			.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
			.build()
	);
	private static final OitPipelineSet XRAY_FILL_OIT_PIPELINES = registerOitPipelines(
		OitPipelineSet.builder("xclipsen_xray_fill", RenderPipeline.builder(getSnippet("OIT_DEBUG_FILLED_SNIPPET")))
			.withoutDepthTest()
			.build()
	);
	private static final RenderType XRAY_FILL = createRenderType(
		"xclipsen_xray_fill",
		RenderSetup.builder(XRAY_FILL_PIPELINE)
			.setOitPipelines(XRAY_FILL_OIT_PIPELINES)
			.sortOnUpload()
			.createRenderSetup()
	);

	private XclipsenRenderLayers() {
	}

	public static RenderType getXrayLine(double width) {
		return XRAY_LINES.computeIfAbsent(width, XclipsenRenderLayers::createXrayLineLayer);
	}

	public static RenderType getXrayFill() {
		return XRAY_FILL;
	}

	private static RenderType createXrayLineLayer(double width) {
		return createRenderType(
			"xclipsen_xray_line_" + width,
			RenderSetup.builder(XRAY_LINE_PIPELINE)
				.setOitPipelines(XRAY_LINE_OIT_PIPELINES)
				.createRenderSetup()
		);
	}

	private static RenderPipeline.Snippet getSnippet(String name) {
		try {
			Field field = RenderPipelines.class.getDeclaredField(name);
			field.setAccessible(true);
			return (RenderPipeline.Snippet)field.get(null);
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	private static RenderPipeline registerPipeline(RenderPipeline pipeline) {
		try {
			Method method = RenderPipelines.class.getDeclaredMethod("register", RenderPipeline.class);
			method.setAccessible(true);
			return (RenderPipeline)method.invoke(null, pipeline);
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	private static OitPipelineSet registerOitPipelines(OitPipelineSet pipelines) {
		try {
			Method method = RenderPipelines.class.getDeclaredMethod("register", OitPipelineSet.class);
			method.setAccessible(true);
			return (OitPipelineSet)method.invoke(null, pipelines);
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	private static RenderType createRenderType(String name, RenderSetup setup) {
		try {
			Method method = RenderType.class.getDeclaredMethod("create", String.class, RenderSetup.class);
			method.setAccessible(true);
			return (RenderType)method.invoke(null, name, setup);
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}
	}
}
