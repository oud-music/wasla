package com.wasla.cast;

import android.content.Context;
import android.graphics.Typeface;

import java.util.HashMap;
import java.util.Map;

/**
 * beIN New Arabic for every string in the app. The TTFs live in assets/fonts so a
 * different face (English, say) only needs those files replaced.
 */
public final class Fonts {

    private static final Map<String, Typeface> CACHE = new HashMap<>();

    private Fonts() {
    }

    public static Typeface of(Context ctx, String weight) {
        String key = weight == null ? "regular" : weight;
        Typeface t = CACHE.get(key);
        if (t != null) return t;
        try {
            t = Typeface.createFromAsset(ctx.getApplicationContext().getAssets(), "fonts/" + key + ".ttf");
        } catch (Exception e) {
            t = Typeface.DEFAULT;
        }
        CACHE.put(key, t);
        return t;
    }

    public static Typeface regular(Context c) {
        return of(c, "regular");
    }

    public static Typeface light(Context c) {
        return of(c, "light");
    }

    public static Typeface demi(Context c) {
        return of(c, "demibold");
    }

    public static Typeface bold(Context c) {
        return of(c, "bold");
    }
}
