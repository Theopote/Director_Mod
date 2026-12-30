#version 330

uniform sampler2D ColorSampler;
uniform sampler2D DepthSampler;

layout(std140) uniform Lens {
    float NearPlane;
    float FarPlane;
    float FocusDistance;
    float Aperture;
};

in vec2 texCoord;
out vec4 fragColor;

// Precomputed 12-tap Vogel Disk unit offsets: vec2(cos(i * 2.399963), sin(i * 2.399963)) * sqrt((i + 0.5) / 12.0)
// Eliminates 12 sqrt + 12 cos + 12 sin per blurred pixel while preserving exact sample coordinates.
const vec2 VOGEL_OFFSETS[12] = vec2[12](
    vec2( 0.2041241,  0.0000000),
    vec2(-0.2606992,  0.2388219),
    vec2( 0.0399040, -0.4546878),
    vec2( 0.3285948,  0.4285932),
    vec2(-0.6030115, -0.1066637),
    vec2( 0.5712246, -0.3633673),
    vec2(-0.1910626,  0.7107473),
    vec2(-0.3643801, -0.7015890),
    vec2( 0.7905572,  0.2887086),
    vec2(-0.8224418,  0.3394940),
    vec2( 0.3964697, -0.8472377),
    vec2( 0.2929848,  0.9340735)
);

float viewDepth(vec2 uv, float nearTimesFar, float depthRange) {
    float depth = clamp(texture(DepthSampler, uv).r, 0.0, 1.0);
    float denom = max(FarPlane - depth * depthRange, 1e-5);
    return nearTimesFar / denom;
}

void main() {
    vec4 center = texture(ColorSampler, texCoord);
    float nearTimesFar = NearPlane * FarPlane;
    float depthRange = FarPlane - NearPlane;
    float distance = max(viewDepth(texCoord, nearTimesFar, depthRange), 1e-5);
    float defocus = abs(distance - FocusDistance) / max(distance, NearPlane);
    float radius = min(defocus * 12.0 / Aperture, 16.0);
    if (radius < 0.05) {
        fragColor = center;
        return;
    }

    vec2 texSize = vec2(textureSize(ColorSampler, 0));
    vec2 invTexSize = 1.0 / texSize;
    vec2 halfTexel = 0.5 * invTexSize;
    vec2 uvMax = vec2(1.0) - halfTexel;
    vec2 pixelRadius = (radius * texSize.y * (1.0 / 1080.0)) * invTexSize;
    float invDistance = 1.0 / distance;

    vec3 sum = center.rgb;
    float weightSum = 1.0;
    for (int i = 0; i < 12; ++i) {
        vec2 uv = clamp(texCoord + VOGEL_OFFSETS[i] * pixelRadius, halfTexel, uvMax);
        // Suppress foreground color bleeding across depth discontinuities.
        float neighbor = viewDepth(uv, nearTimesFar, depthRange);
        float weight = smoothstep(0.65, 0.98, neighbor * invDistance);
        sum += texture(ColorSampler, uv).rgb * weight;
        weightSum += weight;
    }
    vec3 blurred = sum / weightSum;
    float blend = smoothstep(0.05, 0.5, radius);
    fragColor = vec4(mix(center.rgb, blurred, blend), center.a);
}
