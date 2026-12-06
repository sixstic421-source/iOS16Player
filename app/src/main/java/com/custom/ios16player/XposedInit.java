package com.custom.ios16player;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class XposedInit implements IXposedHookLoadPackage {

    private static final int TAG_SEEK_WRAPPED = 0x7f0b9911;
    private static final int OVERLAY_ID = 0x7f0b9912;

    private volatile int currentSbState = 1;
    private volatile boolean isArtExpanded = false;
    private volatile Bitmap currentArtwork = null;
    private ImageView fullscreenArtView = null;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"com.android.systemui".equals(lpparam.packageName)) return;

        hookStatusBarState(lpparam.classLoader);
        hookNotificationShadeWindow(lpparam.classLoader);
        hookMediaControlPanel(lpparam.classLoader);
    }

    private void hookStatusBarState(ClassLoader cl) {
        try {
            Class sbStateClass = XposedHelpers.findClass(
                "com.android.systemui.statusbar.StatusBarStateControllerImpl", cl
            );
            XposedBridge.hookAllMethods(sbStateClass, "setState", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length > 0 && param.args[0] instanceof Integer) {
                        currentSbState = (Integer) param.args[0];
                        updateFullscreenArtVisibility();
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("iOS16Player: StatusBarState error: " + t.getMessage());
        }
    }

    private void hookNotificationShadeWindow(ClassLoader cl) {
        try {
            Class shadeWinClass = XposedHelpers.findClass(
                "com.android.systemui.shade.NotificationShadeWindowView", cl
            );
            XposedHelpers.findAndHookMethod(shadeWinClass, "onFinishInflate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    ViewGroup root = (ViewGroup) param.thisObject;
                    if (root.findViewById(OVERLAY_ID) != null) return;

                    Context ctx = root.getContext();
                    ImageView iv = new ImageView(ctx);
                    iv.setId(OVERLAY_ID);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setVisibility(View.GONE);
                    iv.setAlpha(0f);
                    iv.setOnClickListener(v -> {
                        isArtExpanded = false;
                        updateFullscreenArtVisibility();
                    });

                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    );
                    root.addView(iv, 0, lp);
                    fullscreenArtView = iv;
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("iOS16Player: ShadeWindow error: " + t.getMessage());
        }
    }

    private void updateFullscreenArtVisibility() {
        final ImageView iv = fullscreenArtView;
        if (iv == null) return;

        iv.post(() -> {
            boolean shouldShow = (currentSbState == 1) && isArtExpanded && (currentArtwork != null);
            if (shouldShow) {
                iv.setImageBitmap(currentArtwork);
                if (iv.getVisibility() != View.VISIBLE) {
                    iv.setVisibility(View.VISIBLE);
                    iv.animate().alpha(0.92f).setDuration(220).start();
                }
            } else {
                if (iv.getVisibility() == View.VISIBLE) {
                    iv.animate().alpha(0f).setDuration(180).withEndAction(() -> iv.setVisibility(View.GONE)).start();
                }
            }
        });
    }

    private void hookMediaControlPanel(ClassLoader cl) {
        String[] candidates = new String[] {
            "com.android.systemui.media.controls.ui.controller.MediaControlPanel",
            "com.android.systemui.media.controls.ui.MediaControlPanel",
            "com.android.systemui.media.MediaControlPanel"
        };

        Class panelClass = null;
        for (String name : candidates) {
            try {
                panelClass = XposedHelpers.findClass(name, cl);
                break;
            } catch (Throwable ignored) {}
        }
        if (panelClass == null) return;

        XposedBridge.hookAllMethods(panelClass, "bindPlayer", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object panel = param.thisObject;
                    Object mediaData = param.args.length > 0 ? param.args[0] : null;
                    extractArtwork(panel, mediaData);
                    applyFrostedAdaptiveStyle(panel);
                } catch (Throwable t) {
                    XposedBridge.log("iOS16Player: bindPlayer error: " + t.getMessage());
                }
            }
        });
    }

    private void extractArtwork(Object panel, Object mediaData) {
        if (mediaData == null) return;
        try {
            Object artworkIcon = XposedHelpers.callMethod(mediaData, "getArtwork");
            if (artworkIcon instanceof Icon) {
                View playerView = getPlayerRootView(panel);
                if (playerView != null) {
                    Drawable d = ((Icon) artworkIcon).loadDrawable(playerView.getContext());
                    if (d != null) {
                        currentArtwork = drawableToBitmap(d);
                        updateFullscreenArtVisibility();
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private View getPlayerRootView(Object panel) {
        try {
            Object holder = getMediaViewHolder(panel);
            if (holder != null) {
                return (View) XposedHelpers.getObjectField(holder, "player");
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private Object getMediaViewHolder(Object panel) {
        try {
            Object h = XposedHelpers.getObjectField(panel, "mMediaViewHolder");
            if (h != null) return h;
        } catch (Throwable ignored) {}
        try {
            return XposedHelpers.callMethod(panel, "getMediaViewHolder");
        } catch (Throwable ignored) {}
        return null;
    }

    private void applyFrostedAdaptiveStyle(Object panel) {
        Object holder = getMediaViewHolder(panel);
        if (holder == null) return;

        ViewGroup player = (ViewGroup) XposedHelpers.getObjectField(holder, "player");
        if (player == null) return;

        Context ctx = player.getContext();
        boolean isDark = (ctx.getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        // Адаптивный матово-прозрачный цвет (Monet + мягкий оттенок обложки, альфа ~66%)
        int baseColor = resolveDynamicColor(
            ctx,
            isDark ? "system_neutral1_800" : "system_neutral1_100",
            isDark ? Color.parseColor("#232B2E") : Color.parseColor("#EEF2F5")
        );
        if (currentArtwork != null) {
            int artTint = extractMutedColor(currentArtwork, baseColor);
            baseColor = blendColors(baseColor, artTint, 0.22f);
        }
        int frostedBg = applyAlpha(baseColor, 0xA8); // ~66% непрозрачности (матовая прозрачность)

        GradientDrawable cardDrawable = new GradientDrawable();
        cardDrawable.setShape(GradientDrawable.RECTANGLE);
        cardDrawable.setCornerRadius(dpToPx(ctx, 26f));
        cardDrawable.setColor(frostedBg);

        player.setBackground(cardDrawable);
        player.setClipToOutline(true);

        // Убираем непрозрачный фон у внутренних контейнеров, если AOSP их красит
        int bgId = getViewId(ctx, "media_background");
        if (bgId != 0) {
            View bgView = player.findViewById(bgId);
            if (bgView != null) bgView.setVisibility(View.GONE);
        }

        int primaryText = isDark ? Color.parseColor("#F5F7FA") : Color.parseColor("#181C1F");
        int secondaryText = isDark ? Color.parseColor("#C2CBD1") : Color.parseColor("#525B61");

        View rawAlbum = getRawFieldView(holder, "albumView");
        ImageView albumView = (rawAlbum instanceof ImageView) ? (ImageView) rawAlbum : null;

        View rawTitle = getRawFieldView(holder, "titleText");
        TextView titleText = (rawTitle instanceof TextView) ? (TextView) rawTitle : null;

        View rawArtist = getRawFieldView(holder, "artistText");
        TextView artistText = (rawArtist instanceof TextView) ? (TextView) rawArtist : null;

        View rawSeek = getRawFieldView(holder, "seekBar");
SeekBar seekBar = (rawSeek instanceof SeekBar) ? (SeekBar) rawSeek : null;
View rawElapsed = getRawFieldView(holder, "elapsedTimeView");
TextView elapsedTime = (rawElapsed instanceof TextView) ? (TextView) rawElapsed : null;
View rawTotal = getRawFieldView(holder, "totalTimeView");
TextView totalTime = (rawTotal instanceof TextView) ? (TextView) rawTotal : null;
View rawPrev = getRawFieldView(holder, "actionPrev");
ImageButton actionPrev = (rawPrev instanceof ImageButton) ? (ImageButton) rawPrev : null;
View rawPlay = getRawFieldView(holder, "actionPlayPause");
ImageButton actionPlayPause = (rawPlay instanceof ImageButton) ? (ImageButton) rawPlay : null;
View rawNext = getRawFieldView(holder, "actionNext");
ImageButton actionNext = (rawNext instanceof ImageButton) ? (ImageButton) rawNext : null;
if (titleText != null) titleText.setTextColor(primaryText);
if (artistText != null) artistText.setTextColor(secondaryText);
// Увеличиваем мини-обложку как на 1-м макете (64dp) + скругление 14dp
if (albumView != null) {
int targetArtSize = (int) dpToPx(ctx, 64f);
ViewGroup.LayoutParams lp = albumView.getLayoutParams();
if (lp != null && (lp.width != targetArtSize || lp.height != targetArtSize)) {
lp.width = targetArtSize;
lp.height = targetArtSize;
albumView.setLayoutParams(lp);
}
final float artRadius = dpToPx(ctx, 14f);
albumView.setScaleType(ImageView.ScaleType.CENTER_CROP);
albumView.setClipToOutline(true);
albumView.setOutlineProvider(new ViewOutlineProvider() {
@Override
public void getOutline(View view, Outline outline) {
outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), artRadius);
}
});
albumView.setOnClickListener(v -> {
if (currentSbState == 1) {
isArtExpanded = !isArtExpanded;
updateFullscreenArtVisibility();
}
});
}
// Оставляем волнистый SeekBar, красим в светлый/темный тон и ставим тайминги по краям
if (seekBar != null) {
seekBar.setProgressTintList(ColorStateList.valueOf(primaryText));
seekBar.setThumbTintList(ColorStateList.valueOf(primaryText));
seekBar.setSecondaryProgressTintList(ColorStateList.valueOf(applyAlpha(primaryText, 0x4D)));
arrangeSeekRowWithTimes(seekBar, elapsedTime, totalTime, primaryText);
}
// Увеличиваем центральную кнопку Паузы/Пуска как на 1-м макете
if (actionPlayPause != null) {
actionPlayPause.setBackground(null);
actionPlayPause.setImageTintList(ColorStateList.valueOf(primaryText));
actionPlayPause.setScaleType(ImageView.ScaleType.FIT_CENTER);
actionPlayPause.setScaleX(1.38f);
actionPlayPause.setScaleY(1.38f);
}
if (actionPrev != null) {
actionPrev.setImageTintList(ColorStateList.valueOf(primaryText));
}
if (actionNext != null) {
actionNext.setImageTintList(ColorStateList.valueOf(primaryText));
}
}
private void arrangeSeekRowWithTimes(SeekBar seekBar, TextView elapsedTime, TextView totalTime, int textColor) {
if (elapsedTime != null) {
elapsedTime.setVisibility(View.VISIBLE);
elapsedTime.setTextColor(textColor);
elapsedTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
}
if (totalTime != null) {
totalTime.setVisibility(View.VISIBLE);
totalTime.setTextColor(textColor);
totalTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
}
if (seekBar.getTag(TAG_SEEK_WRAPPED) != null) return;
if (elapsedTime == null || totalTime == null) return;
if (!(seekBar.getParent() instanceof ViewGroup)) return;
ViewGroup parent = (ViewGroup) seekBar.getParent();
// Если они уже лежат в одном горизонтальном LinearLayout — просто убеждаемся в порядке
if (parent instanceof LinearLayout && ((LinearLayout) parent).getOrientation() == LinearLayout.HORIZONTAL) {
seekBar.setTag(TAG_SEEK_WRAPPED, Boolean.TRUE);
return;
}
int index = parent.indexOfChild(seekBar);
ViewGroup.LayoutParams origLp = seekBar.getLayoutParams();
parent.removeView(seekBar);
if (elapsedTime.getParent() instanceof ViewGroup) {
((ViewGroup) elapsedTime.getParent()).removeView(elapsedTime);
}
if (totalTime.getParent() instanceof ViewGroup) {
((ViewGroup) totalTime.getParent()).removeView(totalTime);
}
Context ctx = seekBar.getContext();
LinearLayout row = new LinearLayout(ctx);
row.setOrientation(LinearLayout.HORIZONTAL);
row.setGravity(Gravity.CENTER_VERTICAL);
LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
);
leftLp.setMarginEnd((int) dpToPx(ctx, 8f));
row.addView(elapsedTime, leftLp);
LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
);
row.addView(seekBar, seekLp);
LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
);
rightLp.setMarginStart((int) dpToPx(ctx, 8f));
row.addView(totalTime, rightLp);
parent.addView(row, index, origLp);
seekBar.setTag(TAG_SEEK_WRAPPED, Boolean.TRUE);
}
private View getRawFieldView(Object holder, String fieldName) {
try {
Object val = XposedHelpers.getObjectField(holder, fieldName);
if (val instanceof View) return (View) val;
} catch (Throwable ignored) {}
return null;
}
private int getViewId(Context ctx, String name) {
return ctx.getResources().getIdentifier(name, "id", "com.android.systemui");
}
private int resolveDynamicColor(Context ctx, String resName, int fallback) {
try {
int id = ctx.getResources().getIdentifier(resName, "color", "android");
if (id != 0) return ctx.getColor(id);
} catch (Throwable ignored) {}
return fallback;
}
private int extractMutedColor(Bitmap bmp, int fallback) {
try {
Bitmap scaled = Bitmap.createScaledBitmap(bmp, 8, 8, true);
long r = 0, g = 0, b = 0;
int count = 0;
for (int x = 0; x < 8; x++) {
for (int y = 0; y < 8; y++) {
int p = scaled.getPixel(x, y);
r += Color.red(p);
g += Color.green(p);
b += Color.blue(p);
count++;
}
}
return Color.rgb((int) (r / count), (int) (g / count), (int) (b / count));
} catch (Throwable ignored) {
return fallback;
}
}
private int blendColors(int c1, int c2, float ratio) {
float inv = 1f - ratio;
int r = (int) (Color.red(c1) * inv + Color.red(c2) * ratio);
int g = (int) (Color.green(c1) * inv + Color.green(c2) * ratio);
int b = (int) (Color.blue(c1) * inv + Color.blue(c2) * ratio);
return Color.rgb(r, g, b);
}
private int applyAlpha(int color, int alpha) {
return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
}
private Bitmap drawableToBitmap(Drawable drawable) {
if (drawable instanceof BitmapDrawable) {
Bitmap bmp = ((BitmapDrawable) drawable).getBitmap();
if (bmp != null) return bmp;
}
int w = Math.max(1, drawable.getIntrinsicWidth());
int h = Math.max(1, drawable.getIntrinsicHeight());
Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
Canvas canvas = new Canvas(bitmap);
drawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
drawable.draw(canvas);
return bitmap;
}
private float dpToPx(Context ctx, float dp) {
return TypedValue.applyDimension(
TypedValue.COMPLEX_UNIT_DIP,
dp,
ctx.getResources().getDisplayMetrics()
);
}
}
