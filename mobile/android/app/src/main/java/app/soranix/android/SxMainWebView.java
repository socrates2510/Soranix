package app.soranix.android;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;

import com.getcapacitor.CapacitorWebView;

/**
 * Soranix's page keeps running as if on screen while the app is in the background: it decides
 * when a song has ended and starts the next one, so it mustn't be slowed down (hidden pages get
 * their timers held back, eventually to once a minute).
 */
public class SxMainWebView extends CapacitorWebView {
    public SxMainWebView(Context context, AttributeSet attrs) { super(context, attrs); }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(View.VISIBLE);   // (in the background Android says GONE)
    }
}
