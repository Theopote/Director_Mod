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
    float depth = texture(DepthSampler, uv).r;
    return NearPlane * FarPlane / (FarPlane - depth * (FarPlane - NearPlane));
}

void main() {
    vec4 center = texture(ColorSampler, texCoord);
    float distance = viewDepth(texCoord);
    float defocus = abs(distance - FocusDistance) / max(distance, NearPlane);
    float radius = min(defocus * 12.0 / Aperture, 16.0);
    if (radius < 0.5) {
        fragColor = center;
        return;
    }

    vec2 pixelRadius = (radius * float(textureSize(ColorSampler, 0).y) / 1080.0)
            / vec2(textureSize(ColorSampler, 0));
    vec3 sum = center.rgb;
    float weightSum = 1.0;
    for (int i = 0; i < 12; ++i) {
        float angle = float(i) * 2.399963;
        float ring = sqrt((float(i) + 0.5) / 12.0);
        vec2 uv = texCoord + vec2(cos(angle), sin(angle)) * ring * pixelRadius;
        // Suppress foreground color bleeding across depth discontinuities.
        float neighbor = viewDepth(uv);
        float weight = smoothstep(0.65, 0.98, neighbor / distance);
        sum += texture(ColorSampler, uv).rgb * weight;
        weightSum += weight;
    }
    fragColor = vec4(sum / weightSum, center.a);
}
