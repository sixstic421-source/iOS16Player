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

    private static final int TAG_APPLIED = 0x7f0b9901;
    private static final int OVERLAY_ID = 0x7f0b9902;

    private volatile int currentSbState = 1;
    private volatile boolean isArtExpanded = false;
    private volatile Bitmap currentArtwork = null;
    private ImageView fullscreenArtView = null;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!"com.android.systemui".equals(lpparam.packageName)) return;

        XposedBridge.log("iOS16Player: loaded in SystemUI");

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
            XposedBridge.log("iOS16Player: StatusBarState hook error: " + t.getMessage());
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
            XposedBridge.log("iOS16Player: ShadeWindow hook error: " + t.getMessage());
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

        if (panelClass == null) {
            XposedBridge.log("iOS16Player: MediaControlPanel class not found");
            return;
        }

        XposedBridge.hookAllMethods(panelClass, "bindPlayer", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object panel = param.thisObject;
                    Object mediaData = param.args.length > 0 ? param.args[0] : null;
                    extractArtwork(panel, mediaData);
                    styleMediaViewHolder(panel);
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
            Object holder = XposedHelpers.getObjectField(panel, "mMediaViewHolder");
            if (holder == null) {
                holder = XposedHelpers.callMethod(panel, "getMediaViewHolder");
            }
            if (holder != null) {
                return (View) XposedHelpers.getObjectField(holder, "player");
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void styleMediaViewHolder(Object panel) {
        Object holder = null;
        try {
            holder = XposedHelpers.getObjectField(panel, "mMediaViewHolder");
        } catch (Throwable ignored) {}
        if (holder == null) {
            try {
                holder = XposedHelpers.callMethod(panel, "getMediaViewHolder");
            } catch (Throwable ignored) {}
        }
        if (holder == null) return;

        ViewGroup player = (ViewGroup) XposedHelpers.getObjectField(holder, "player");
        if (player == null) return;

        Context ctx = player.getContext();
        boolean isDark = (ctx.getResources().getConfiguration().uiMode
            & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        int cardBg = resolveDynamicColor(ctx, isDark ? "system_neutral1_800" : "system_neutral1_100",
            isDark ? Color.parseColor("#E61E2229") : Color.parseColor("#E6F2F4F8"));
        int pillBg = resolveDynamicColor(ctx, isDark ? "system_accent1_700" : "system_accent1_200",
            isDark ? Color.parseColor("#3B4856") : Color.parseColor("#D3E3FD"));
        int primaryText = isDark ? Color.parseColor("#F2F4F8") : Color.parseColor("#191C20");
        int secondaryText = isDark ? Color.parseColor("#B0B7C3") : Color.parseColor("#5C6370");

        GradientDrawable cardDrawable = new GradientDrawable();
        cardDrawable.setShape(GradientDrawable.RECTANGLE);
        cardDrawable.setCornerRadius(dpToPx(ctx, 26f));
        cardDrawable.setColor(cardBg);

        player.setBackground(cardDrawable);
        player.setClipToOutline(true);

        View rawAlbum = getRawFieldView(holder, "albumView");
        ImageView albumView = (rawAlbum instanceof ImageView) ? (ImageView) rawAlbum : null;

        View rawTitle = getRawFieldView(holder, "titleText");
        TextView titleText = (rawTitle instanceof TextView) ? (TextView) rawTitle : null;

        View rawArtist = getRawFieldView(holder, "artistText");
        TextView artistText = (rawArtist instanceof TextView) ? (TextView) rawArtist : null;

        View rawSeamless = getRawFieldView(holder, "seamless");
        ViewGroup seamless = (rawSeamless instanceof ViewGroup) ? (ViewGroup) rawSeamless : null;

        View rawSeek = getRawFieldView(holder, "seekBar");
        SeekBar seekBar = (rawSeek instanceof SeekBar) ? (SeekBar) rawSeek : null;

        View rawPrev = getRawFieldView(holder, "actionPrev");
ImageButton actionPrev = (rawPrev instanceof ImageButton) ? (ImageButton) rawPrev : null;
View rawPlay = getRawFieldView(holder, "actionPlayPause");
ImageButton actionPlayPause = (rawPlay instanceof ImageButton) ? (ImageButton) rawPlay : null;
View rawNext = getRawFieldView(holder, "actionNext");
ImageButton actionNext = (rawNext instanceof ImageButton) ? (ImageButton) rawNext : null;
if (titleText != null) titleText.setTextColor(primaryText);
if (artistText != null) artistText.setTextColor(secondaryText);
if (seamless != null) {
GradientDrawable pillDrawable = new GradientDrawable();
pillDrawable.setShape(GradientDrawable.RECTANGLE);
pillDrawable.setCornerRadius(dpToPx(ctx, 16f));
pillDrawable.setColor(pillBg);
seamless.setBackground(pillDrawable);
}
if (seekBar != null) {
seekBar.setProgressTintList(ColorStateList.valueOf(primaryText));
seekBar.setThumbTintList(ColorStateList.valueOf(primaryText));
}
int[] extraActions = new int[] {
getViewId(ctx, "action0"),
getViewId(ctx, "action4"),
getViewId(ctx, "actions_overflow")
};
for (int id : extraActions) {
if (id != 0) {
View v = player.findViewById(id);
if (v != null) v.setVisibility(View.GONE);
}
}
if (albumView != null) {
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
if (actionPrev != null) actionPrev.setImageTintList(ColorStateList.valueOf(primaryText));
if (actionNext != null) actionNext.setImageTintList(ColorStateList.valueOf(primaryText));
if (actionPlayPause != null) {
actionPlayPause.setImageTintList(ColorStateList.valueOf(primaryText));
actionPlayPause.setBackground(null);
}
if (player.getTag(TAG_APPLIED) == null) {
player.setTag(TAG_APPLIED, Boolean.TRUE);
rebuildIosLayout(player, albumView, titleText, artistText, seamless, seekBar, actionPrev, actionPlayPause, actionNext);
}
}
private void rebuildIosLayout(
ViewGroup root,
ImageView albumView,
TextView titleText,
TextView artistText,
ViewGroup seamless,
SeekBar seekBar,
ImageButton actionPrev,
ImageButton actionPlayPause,
ImageButton actionNext
) {
Context ctx = root.getContext();
int pad = (int) dpToPx(ctx, 16f);
int artSize = (int) dpToPx(ctx, 54f);
LinearLayout mainCol = new LinearLayout(ctx);
mainCol.setOrientation(LinearLayout.VERTICAL);
mainCol.setPadding(pad, pad, pad, pad);
LinearLayout topRow = new LinearLayout(ctx);
topRow.setOrientation(LinearLayout.HORIZONTAL);
topRow.setGravity(Gravity.CENTER_VERTICAL);
if (albumView != null) {
detachView(albumView);
LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(artSize, artSize);
artLp.setMarginEnd((int) dpToPx(ctx, 12f));
topRow.addView(albumView, artLp);
}
LinearLayout textCol = new LinearLayout(ctx);
textCol.setOrientation(LinearLayout.VERTICAL);
LinearLayout.LayoutParams textColLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
textColLp.setMarginEnd((int) dpToPx(ctx, 8f));
if (titleText != null) {
detachView(titleText);
titleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
titleText.setSingleLine(true);
textCol.addView(titleText);
}
if (artistText != null) {
detachView(artistText);
artistText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
artistText.setSingleLine(true);
textCol.addView(artistText);
}
topRow.addView(textCol, textColLp);
if (seamless != null) {
detachView(seamless);
topRow.addView(seamless);
}
mainCol.addView(topRow, new LinearLayout.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
));
if (seekBar != null) {
detachView(seekBar);
LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
);
seekLp.topMargin = (int) dpToPx(ctx, 12f);
seekLp.bottomMargin = (int) dpToPx(ctx, 6f);
mainCol.addView(seekBar, seekLp);
}
LinearLayout controlsRow = new LinearLayout(ctx);
controlsRow.setOrientation(LinearLayout.HORIZONTAL);
controlsRow.setGravity(Gravity.CENTER);
int btnSize = (int) dpToPx(ctx, 44f);
int playSize = (int) dpToPx(ctx, 52f);
int btnGap = (int) dpToPx(ctx, 28f);
if (actionPrev != null) {
detachView(actionPrev);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(btnSize, btnSize);
lp.setMarginEnd(btnGap);
controlsRow.addView(actionPrev, lp);
}
if (actionPlayPause != null) {
detachView(actionPlayPause);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(playSize, playSize);
controlsRow.addView(actionPlayPause, lp);
}
if (actionNext != null) {
detachView(actionNext);
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(btnSize, btnSize);
lp.setMarginStart(btnGap);
controlsRow.addView(actionNext, lp);
}
mainCol.addView(controlsRow, new LinearLayout.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
));
root.removeAllViews();
root.addView(mainCol, new ViewGroup.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
));
}
private void detachView(View v) {
if (v != null && v.getParent() instanceof ViewGroup) {
((ViewGroup) v.getParent()).removeView(v);
}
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
