package com.babbaj.pathfinder;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gl.GlUsage;
import net.minecraft.client.gl.ShaderProgram;
import net.minecraft.client.gl.ShaderProgramKeys;
import net.minecraft.client.gl.VertexBuffer;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.List;

public class PathRenderer {
    private final VertexBuffer buffer;
    // vertices are stored relative to this to keep float precision at large coordinates
    private final Vec3d origin;

    public PathRenderer(List<BlockPos> path, Vec3d origin) {
        if (path.size() < 2) throw new IllegalArgumentException("path must have at least 2 points");
        this.origin = origin;

        BufferBuilder builder = Tessellator.getInstance().begin(VertexFormat.DrawMode.DEBUG_LINE_STRIP, VertexFormats.POSITION_COLOR);
        for (BlockPos pos : path) {
            builder.vertex((float) (pos.getX() - origin.x), (float) (pos.getY() - origin.y), (float) (pos.getZ() - origin.z))
                .color(0, 0, 255, 255);
        }

        this.buffer = new VertexBuffer(GlUsage.STATIC_WRITE);
        this.buffer.bind();
        this.buffer.upload(builder.end());
        VertexBuffer.unbind();
    }

    public static void preRender() {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.lineWidth(1.f);
    }

    public static void postRender() {
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
    }

    /**
     * @param positionMatrix camera rotation matrix (no translation)
     * @param cameraPos      interpolated camera position
     */
    public void drawLine(Matrix4f positionMatrix, Matrix4f projectionMatrix, Vec3d cameraPos) {
        ShaderProgram shader = RenderSystem.setShader(ShaderProgramKeys.POSITION_COLOR);
        if (shader == null) return;

        Vec3d translation = this.origin.subtract(cameraPos);
        Matrix4f view = new Matrix4f(positionMatrix).translate((float) translation.x, (float) translation.y, (float) translation.z);

        this.buffer.bind();
        this.buffer.draw(view, projectionMatrix, shader);
        VertexBuffer.unbind();
    }

    // Must be called before throwing away this renderer
    public void deleteBuffer() {
        this.buffer.close();
    }
}
