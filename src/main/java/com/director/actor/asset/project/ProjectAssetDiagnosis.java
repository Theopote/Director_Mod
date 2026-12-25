package com.director.actor.asset.project;

import java.util.Objects;

/** Explicit missing vs corrupt vs unsupported vs illegal — never silent. */
public record ProjectAssetDiagnosis(
        ProjectAssetRef ref,
        Severity severity,
        Code code,
        String message
) {
    public enum Severity { INFO, WARNING, ERROR }

    public enum Code {
        MISSING,
        CORRUPT,
        UNSUPPORTED,
        ILLEGAL,
        CYCLE,
        HASH_MISMATCH,
        LENGTH_MISMATCH,
        BUDGET_EXCEEDED,
        SECURITY
    }

    public static ProjectAssetDiagnosis budget(ProjectAssetRef ref, String detail) {
        return new ProjectAssetDiagnosis(ref, Severity.ERROR, Code.BUDGET_EXCEEDED, detail);
    }

    public static ProjectAssetDiagnosis security(ProjectAssetRef ref, String detail) {
        return new ProjectAssetDiagnosis(ref, Severity.ERROR, Code.SECURITY, detail);
    }

    public ProjectAssetDiagnosis {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(code, "code");
        message = message == null ? code.name() : message;
    }

    public static ProjectAssetDiagnosis missing(ProjectAssetRef ref, String detail) {
        return new ProjectAssetDiagnosis(ref, Severity.ERROR, Code.MISSING, detail);
    }

    public static ProjectAssetDiagnosis corrupt(ProjectAssetRef ref, String detail) {
        return new ProjectAssetDiagnosis(ref, Severity.ERROR, Code.CORRUPT, detail);
    }

    public static ProjectAssetDiagnosis illegal(ProjectAssetRef ref, String detail) {
        return new ProjectAssetDiagnosis(ref, Severity.ERROR, Code.ILLEGAL, detail);
    }

    public static ProjectAssetDiagnosis cycle(ProjectAssetRef ref, String detail) {
        return new ProjectAssetDiagnosis(ref, Severity.ERROR, Code.CYCLE, detail);
    }
}
