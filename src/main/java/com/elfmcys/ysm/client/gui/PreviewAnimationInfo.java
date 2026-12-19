package com.elfmcys.ysm.client.gui;

import com.elfmcys.ysm.client.animation.AnimationRegister;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import org.apache.commons.lang3.StringUtils;

import java.util.Collection;

public class PreviewAnimationInfo {
    private String preview = "";
    private String hover = "";
    private String focus = "";

    private boolean replay;

    public static String defaultClip(ModelRenderTarget target) {
        var spm = target.spmResources();
        return spm == null ? AnimationRegister.IDLE : defaultClip(
                target.info().getSettings().previewAnimation().orElse(""), spm.clips());
    }

    public static String defaultClip(String authored, Collection<String> clips) {
        return clips.contains(authored) ? authored : AnimationRegister.IDLE;
    }

    public String resolveClip(Collection<String> clips) {
        if (!AnimationRegister.EMPTY.equals(focus) && clips.contains(focus)) return focus;
        if (!AnimationRegister.EMPTY.equals(hover) && clips.contains(hover)) return hover;
        return defaultClip(preview, clips);
    }

    public void playPreview(String clip) {
        setPreview(clip);
        replay = true;
    }

    public boolean consumeReplay(String clip) {
        if (!replay || !preview.equals(clip)) return false;
        replay = false;
        return true;
    }

    public String getPreview() {
        return preview;
    }

    public void setPreview(String preview) {
        this.preview = preview;
        replay = false;
    }

    public boolean hasPreview() {
        return StringUtils.isNoneBlank(this.preview);
    }

    public boolean hasPreview(String previewAnimation) {
        return hasPreview() && previewAnimation.equals(this.preview);
    }

    public String getHover() {
        return hover;
    }

    public String getFocus() {
        return focus;
    }

    public void setHover(String hover) {
        this.hover = hover;
    }

    public void setFocus(String focus) {
        this.focus = focus;
    }
}
