package com.elfmcys.ysm.client.lang;

import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import net.minecraft.client.Minecraft;

/**
 * 不使用原版的语言文件管理机制，而是直接写一个自己的实现
 */
public class LanguageManager {
    public static String getI18n(ModelRenderTarget data, String key, String defaultValue) {
        String local = Minecraft.getMinecraft().getLanguageManager().getCurrentLanguage().getLanguageCode();
        return getI18n(data, local, key, defaultValue);
    }

    public static String getI18n(ModelRenderTarget data, String local, String key, String defaultValue) {
        return data.info().translateOr(key, local, defaultValue);
    }

}
