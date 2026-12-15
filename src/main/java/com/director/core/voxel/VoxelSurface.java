package com.director.core.voxel;

/** Either a built-in graphic palette entry or a captured registry state. */
public sealed interface VoxelSurface permits VoxelGraphic.Material, VoxelStructure.State {}
