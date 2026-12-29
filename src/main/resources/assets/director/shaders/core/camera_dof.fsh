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

float viewDepth(vec2 uv) {
    float depth = clamp(texture(DepthSampler, uv).r, 0.0, 1.0);
    float denom = max(FarPlane - depth * (FarPlane - NearPlane), 1e-5);
    return NearPlane * FarPlane / denom;
}

void main() {
    vec4 center = texture(ColorSampler, texCoord);
    float distance = max(viewDepth(texCoord), 1e-5);
    float defocus = abs(distance - FocusDistance) / max(distance, NearPlane);
    float radius = min(defocus * 12.0 / Aperture, 16.0);
    if (radius < 0.05) {
        fragColor = center;
        return;
    }

    vec2 texSize = vec2(textureSize(ColorSampler, 0));
    vec2 halfTexel = 0.5 / texSize;
    vec2 pixelRadius = (radius * texSize.y / 1080.0) / texSize;
    vec3 sum = center.rgb;
    float weightSum = 1.0;
    for (int i = 0; i < 12; ++i) {
        float angle = float(i) * 2.399963;
        float ring = sqrt((float(i) + 0.5) / 12.0);
        vec2 uv = clamp(texCoord + vec2(cos(angle), sin(angle)) * ring * pixelRadius,
                halfTexel, vec2(1.0) - halfTexel);
        // Suppress foreground color bleeding across depth discontinuities.
        float neighbor = viewDepth(uv);
        float weight = smoothstep(0.65, 0.98, neighbor / distance);
        sum += texture(ColorSampler, uv).rgb * weight;
        weightSum += weight;
    }
    vec3 blurred = sum / weightSum;
    float blend = smoothstep(0.05, 0.5, radius);
    fragColor = vec4(mix(center.rgb, blurred, blend), center.a);
}
