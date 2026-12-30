package com.director.core.voxel;

import com.director.persistence.AtomicFileWriter;
import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;

/** Versioned local library and portable packs. Never overwrite a changed library. */
public final class VoxelAssetFiles {
    private static final int LIMIT = 32*1024*1024;
    private static final Gson JSON = new Gson();
    private record Pack(int version, List<VoxelAsset> items) {}
    private final Path path;
    private String original;
    private List<VoxelAsset> items;

    private static String read(Path path) throws IOException {
        if (Files.size(path)>LIMIT) throw new IOException("Asset file too large");
        return Files.readString(path);
    }

    public VoxelAssetFiles(Path path) throws IOException {
        this.path = path;
        original = Files.notExists(path) ? null : read(path);
        if (original==null) items = List.of();
        else {
            var pack = JSON.fromJson(original,Pack.class);
            if (pack==null || pack.version()!=1) throw new IOException("Unknown asset format");
            items = VoxelAsset.checked(pack.items());
        }
    }

    public List<VoxelAsset> items() { return items; }

    public void save(List<VoxelAsset> values) throws IOException {
        var checked = VoxelAsset.checked(values);
        String data = JSON.toJson(new Pack(1,checked));
        if (data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>LIMIT)
            throw new IOException("Asset file too large");
        if (original==null ? !Files.notExists(path) : !original.equals(read(path)))
            throw new IOException("Library changed externally");
        AtomicFileWriter.writeString(path,data);
        items = checked;
        original = data;
    }
}
