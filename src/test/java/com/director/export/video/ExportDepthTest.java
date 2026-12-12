package com.director.export.video;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.nio.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
import com.director.timeline.model.camera.CameraViewportProfile.PreviewScalePolicy;

class ExportDepthTest {
    @Test void reconstructsRadialDistanceRatherThanNonlinearDepthAndFlipsTheGlOrigin() {
        var projection=new Matrix4f().perspective((float)Math.PI/2,1,1,100);
        var point=projection.transformProject(new Vector3f(0,0,-5));
        float[] pixels=new float[9];java.util.Arrays.fill(pixels,point.z*.5f+.5f);pixels[0]=1;
        var depth=ExportGpuReadback.distances(FloatBuffer.wrap(pixels),3,3,new Matrix4f(projection).invert(),3,3,1,PreviewScalePolicy.FIT);
        assertEquals(5,depth[4],.0001);assertTrue(depth[0]>5);assertEquals(Float.POSITIVE_INFINITY,depth[6]);
    }
    @Test void alphaUnpremultiplicationHandlesEmptyOpaqueAndPartialCoverage() {
        assertEquals(0,ExportGpuReadback.straight(0x00112233));
        assertEquals(0xFF112233,ExportGpuReadback.straight(0xFF112233));
        assertEquals(0x807F3F1F,ExportGpuReadback.straight(0x80402010));
    }
    @Test void writesFloat32ExrWithoutQuantization(@TempDir Path temp) throws Exception {
        Path file=temp.resolve("depth.exr");float[] values={1.25f,99999.75f,Float.POSITIVE_INFINITY,0.001f};
        DepthExrWriter.write(file,2,2,values);
        var bytes=ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(20000630,bytes.getInt());assertEquals(2,bytes.getInt());
        // Last scanline's float data must remain exact, including positive infinity.
        assertEquals(Float.POSITIVE_INFINITY,bytes.getFloat(bytes.limit()-8));
        assertEquals(.001f,bytes.getFloat(bytes.limit()-4));
        Path fixture=Path.of("build/tmp/export-format-audit/float-depth.exr");
        Files.createDirectories(fixture.getParent());Files.copy(file,fixture,StandardCopyOption.REPLACE_EXISTING);
    }
}
