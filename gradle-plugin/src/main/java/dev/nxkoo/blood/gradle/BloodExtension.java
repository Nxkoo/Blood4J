package dev.nxkoo.blood.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/** One Blood package, one generated class, one or more native targets. */
public abstract class BloodExtension {
    public abstract DirectoryProperty getSourceDirectory();
    public abstract Property<String> getModuleName();
    public abstract Property<String> getPackageName();
    public abstract Property<String> getClassName();
    public abstract ListProperty<String> getTargets();
    public abstract Property<String> getBloodExecutable();
    public abstract Property<String> getClangExecutable();
    public abstract Property<String> getDockerImage();
    public abstract Property<String> getLlvmBin();
    /** Maximum concurrent Win64 IR compiler processes (1..8). */
    public abstract Property<Integer> getWindowsCompilerWorkers();
}
