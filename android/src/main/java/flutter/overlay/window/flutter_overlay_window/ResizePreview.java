package flutter.overlay.window.flutter_overlay_window;

import android.graphics.Bitmap;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;

/** Hold a centered, non-interactive frame while WindowManager relocates the live buffer. */
final class ResizePreview {
    private final WindowManager manager;
    private final View live;
    private final TextureView texture;
    private long previousFrame;
    private final WindowManager.LayoutParams params;
    private final Runnable complete;
    private final float alpha;
    private final WindowManager.LayoutParams copy = new WindowManager.LayoutParams();
    private final ImageView still;
    private final Runnable timeout = this::finish;
    private boolean done;
    private int width, height;

    static ImageView attach(WindowManager manager, View live, WindowManager.LayoutParams params) {
        ImageView view = new ImageView(live.getContext());
        view.setScaleType(ImageView.ScaleType.CENTER);
        WindowManager.LayoutParams layout = new WindowManager.LayoutParams();
        layout.copyFrom(params);
        layout.alpha = 0;
        layout.width = layout.height = 1;
        layout.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        layout.windowAnimations = 0;
        try {
            manager.addView(view, layout);
            return view;
        } catch (RuntimeException unavailable) {
            android.util.Log.w("ResizePreview", "Using direct window resize", unavailable);
            return null;
        }
    }

    ResizePreview(WindowManager manager, ImageView still, View live, TextureView texture, WindowManager.LayoutParams params, Runnable complete) {
        this.manager = manager;
        this.live = live;
        this.texture = texture;
        this.params = params;
        this.complete = complete;
        alpha = params.alpha;
        this.still = still;
    }

    boolean start(int width, int height) {
        if (!texture.isAvailable() || live.getWidth() < 8 || live.getHeight() < 8 ||
                (long) live.getWidth() * live.getHeight() > 4096000) return false;
        this.width = width;
        this.height = height;
        try {
            Bitmap frame = texture.getBitmap();
            if (frame == null) return false;
            still.setImageBitmap(frame);
            copy.copyFrom(params);
            copy.alpha = 0;
            copy.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            copy.windowAnimations = 0;
            manager.updateViewLayout(still, copy);
        } catch (RuntimeException failed) {
            still.setImageDrawable(null);
            return false;
        }
        live.postDelayed(timeout, 600);
        afterDraw(still, this::resize);
        return true;
    }

    private void afterDraw(View view, Runnable action) {
        if (android.os.Build.VERSION.SDK_INT >= 29 && view.isHardwareAccelerated()) {
            view.getViewTreeObserver().registerFrameCommitCallback(() -> view.postOnAnimation(action));
            view.invalidate();
        } else {
            view.postOnAnimation(() -> view.postOnAnimation(() -> view.postOnAnimation(action)));
        }
    }

    private void resize() {
        if (done || !live.isAttachedToWindow()) return;
        // Keep the producer active even on devices that skip fully transparent windows.
        // Keep the two windows' combined opacity within the original touch-through limit.
        copy.alpha = Math.max(0f, alpha - 0.001f);
        manager.updateViewLayout(still, copy);
        params.alpha = 0.001f;
        manager.updateViewLayout(live, params);
        live.postOnAnimation(() -> live.postOnAnimation(() -> {
            if (done || !texture.isAvailable()) return;
            previousFrame = texture.getSurfaceTexture().getTimestamp();
            params.width = width;
            params.height = height;
            manager.updateViewLayout(live, params);
            live.postOnAnimation(this::awaitFrame);
        }));
    }

    private void awaitFrame() {
        if (done || !texture.isAvailable()) return;
        if (live.getWidth() != width || live.getHeight() != height ||
                texture.getSurfaceTexture().getTimestamp() == previousFrame) {
            live.postOnAnimation(this::awaitFrame);
            return;
        }
        afterDraw(live, () -> {
            if (done) return;
            params.alpha = alpha;
            manager.updateViewLayout(live, params);
            copy.alpha = 0;
            manager.updateViewLayout(still, copy);
            afterDraw(live, this::finish);
        });
    }

    void finish() {
        if (done) return;
        done = true;
        live.removeCallbacks(timeout);
        params.width = width;
        params.height = height;
        params.alpha = alpha;
        if (live.isAttachedToWindow()) manager.updateViewLayout(live, params);
        // Keep the original layer order, but release the bitmap and large buffer.
        copy.alpha = 0;
        copy.width = copy.height = 1;
        still.setImageDrawable(null);
        manager.updateViewLayout(still, copy);
        complete.run();
    }
}
