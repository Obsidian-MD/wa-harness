package com.wa.harness;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.widget.Adapter;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.HeaderViewListAdapter;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Adds "Raw JSON" to the floating popup menus across WhatsApp Activities:
 * - Selected Messages in Chats, Groups, and Channels (when ActionBarContextView is visible)
 * - Active Status in StatusPlaybackActivity
 * - Full-screen dump (Activity, Intent, Theme, Fragments, ViewHierarchy) on any other floating menu
 */
public final class WaMessageInspectorHook {
    private static final String TAG = "WaHarness";
    private static final String ACV_CLASS = "androidx.appcompat.widget.ActionBarContextView";
    private static final String AMV_CLASS = "androidx.appcompat.widget.ActionMenuView";
    private static final String STATUS_ACTIVITY = "com.whatsapp.status.playback.StatusPlaybackActivity";
    private static final String RAW_JSON_TITLE = "Raw JSON";
    private static final int WA_MENU_RAW_JSON_ID = 0x57414A53;
    private static final int MAX_BFS_NODES = 420;

    private static final WeakHashMap<Activity, Boolean> sAttachedActivities = new WeakHashMap<>();
    private static final WeakHashMap<View.OnClickListener, Boolean> sWrappedStatusListeners = new WeakHashMap<>();

    private WaMessageInspectorHook() {}

    public static String getRawJsonSaveDirDisplay(Context context) {
        return WaRawJsonViewer.getSaveDirectoryDisplay(context);
    }

    public static void attachToConversation(Activity activity) {
        attachToActivity(activity);
    }

    public static void attachToActivity(Activity activity) {
        if (activity == null) {
            return;
        }
        String name = activity.getClass().getName();
        if (name.startsWith("com.wa.harness.")) {
            return;
        }
        if (sAttachedActivities.containsKey(activity)) {
            return;
        }

        Window window = activity.getWindow();
        if (window == null) {
            return;
        }
        View decor = window.getDecorView();
        if (decor == null) {
            return;
        }
        sAttachedActivities.put(activity, Boolean.TRUE);
        boolean isStatus = STATUS_ACTIVITY.equals(name);
        boolean isMessageScreen = "com.whatsapp.Conversation".equals(name)
                || "com.whatsapp.conversation.conversationrow.album.MediaAlbumActivity".equals(name)
                || "com.whatsapp.conversation.conversationrow.message.StarredMessagesActivity".equals(name)
                || "com.whatsapp.conversation.conversationrow.message.KeptMessagesActivity".equals(name)
                || "com.whatsapp.newsletter.conversation.NewsletterScheduledUpdatesActivity".equals(name);
        Log.i(TAG, "[WaMessageInspectorHook] attached to " + name + " isStatus=" + isStatus);

        if (isStatus) {
            attachToStatusPlayback(activity, decor);
        } else {
            if (isMessageScreen) {
                attachToActionModeBar(activity, decor);
            }
            attachGlobalFloatingMenuWatcher(activity, decor);
        }
    }

    private static void attachGlobalFloatingMenuWatcher(Activity activity, View decor) {
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        decor.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
            if (hasFocus) {
                return;
            }
            Activity act = actRef.get();
            if (act == null || act.isFinishing() || act.isDestroyed()) {
                return;
            }
            View acv = findViewByClassName(decor, ACV_CLASS);
            final Runnable onRawJsonClick;
            if (acv != null && acv.getVisibility() == View.VISIBLE) {
                ensureRawJsonInOverflow(act, acv);
                final View targetAcv = acv;
                onRawJsonClick = () -> openChatSelectionDialog(act, targetAcv);
            } else {
                onRawJsonClick = () -> openFullScreenRawJsonDialog(act);
            }
            injectIntoOpenPopupMenu(act, onRawJsonClick);
            decor.post(() -> injectIntoOpenPopupMenu(act, onRawJsonClick));
            decor.postDelayed(() -> injectIntoOpenPopupMenu(act, onRawJsonClick), 60L);
            decor.postDelayed(() -> injectIntoOpenPopupMenu(act, onRawJsonClick), 160L);
        });
    }

    // =========================================================================
    // Part A: Chats, Groups, and Channels (ActionBarContextView -> "..." overflow)
    // =========================================================================

    @SuppressWarnings("unchecked")
    private static void attachToActionModeBar(Activity activity, View decor) {
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        final WeakReference<View>[] acvRef = new WeakReference[] { new WeakReference<>(null) };
        final boolean[] pendingDelayed = new boolean[] { false };

        ViewTreeObserver vto = decor.getViewTreeObserver();
        vto.addOnGlobalLayoutListener(() -> {
            Activity act = actRef.get();
            if (act == null || act.isFinishing() || act.isDestroyed()) {
                return;
            }
            View acv = acvRef[0].get();
            if (acv == null) {
                Window w = act.getWindow();
                View root = w != null ? w.getDecorView() : null;
                acv = findViewByClassName(root, ACV_CLASS);
                if (acv == null) {
                    return;
                }
                acvRef[0] = new WeakReference<>(acv);
            }
            if (acv.getVisibility() != View.VISIBLE) {
                return;
            }
            ensureRawJsonInOverflow(act, acv);
            if (!pendingDelayed[0]) {
                pendingDelayed[0] = true;
                final View targetAcv = acv;
                decor.postDelayed(() -> {
                    pendingDelayed[0] = false;
                    Activity a = actRef.get();
                    if (a != null && !a.isFinishing() && !a.isDestroyed()
                            && targetAcv.getVisibility() == View.VISIBLE) {
                        ensureRawJsonInOverflow(a, targetAcv);
                    }
                }, 180L);
            }
        });

        // Popup overflow focus loss is handled uniformly by attachGlobalFloatingMenuWatcher.
    }

    private static void ensureRawJsonInOverflow(Activity activity, View acv) {
        try {
            Menu menu = findActionModeMenu(acv);
            if (menu == null) {
                return;
            }
            Object presenter = findActionMenuPresenter(acv);
            MenuItem existing = menu.findItem(WA_MENU_RAW_JSON_ID);
            if (existing == null) {
                forceOverflowAndCompactLimit(presenter);
                MenuItem item = menu.add(Menu.NONE, WA_MENU_RAW_JSON_ID, 99999, RAW_JSON_TITLE);
                enforceNeverActionFlag(item);
                item.setOnMenuItemClickListener(mi -> {
                    openChatSelectionDialog(activity, acv);
                    return true;
                });
                notifyMenuChanged(presenter, menu);
            } else if (!existing.isVisible() || !existing.isEnabled()) {
                forceOverflowAndCompactLimit(presenter);
                existing.setVisible(true);
                existing.setEnabled(true);
                enforceNeverActionFlag(existing);
                existing.setOnMenuItemClickListener(mi -> {
                    openChatSelectionDialog(activity, acv);
                    return true;
                });
                notifyMenuChanged(presenter, menu);
            }
        } catch (Throwable t) {
            Log.w(TAG, "[WaMessageInspectorHook] ensureRawJsonInOverflow WARN: " + t);
        }
    }

    private static void enforceNeverActionFlag(MenuItem item) {
        item.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        // Also invoke MenuItemImpl.setShowAsActionFlags(0) / rewrite integer action flag if needed
        // so AndroidX never promotes our custom item out of the "..." overflow popup on Channels.
        try {
            Method m = item.getClass().getMethod("setShowAsActionFlags", int.class);
            m.invoke(item, MenuItem.SHOW_AS_ACTION_NEVER);
        } catch (Throwable ignored) {
        }
    }

    private static void forceOverflowAndCompactLimit(Object presenter) {
        if (presenter == null) {
            return;
        }
        // In AndroidX ActionMenuPresenter / BaseMenuPresenter:
        // Ensure reserveOverflow is enabled so SHOW_AS_ACTION_NEVER items trigger the "..." button
        // even when a Channel bar only has 1-2 visible actions.
        for (Class<?> c = presenter.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == boolean.class
                        && m.getReturnType() == void.class) {
                    // Skip updateMenuView(boolean) which lives in an interface; target helper setters
                    // like setReserveOverflow(boolean) / setExpandedActionViewsExclusive.
                    if (m.getName().toLowerCase().contains("reserve")
                            || m.getName().toLowerCase().contains("overflow")) {
                        try {
                            m.setAccessible(true);
                            m.invoke(presenter, true);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
    }

    private static Menu findActionModeMenu(View acv) {
        View amv = findViewByClassName(acv, AMV_CLASS);
        if (amv != null) {
            Menu m = invokeGetMenu(amv);
            if (m != null) {
                return m;
            }
        }
        for (Field f : acv.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object val = f.get(acv);
                if (val == null) {
                    continue;
                }
                if (AMV_CLASS.equals(val.getClass().getName())) {
                    Menu m = invokeGetMenu(val);
                    if (m != null) {
                        return m;
                    }
                } else if (val instanceof Menu) {
                    return (Menu) val;
                }
            } catch (Throwable ignored) {
            }
        }
        Object listener = findCloseButtonListener(acv);
        if (listener != null) {
            Menu m = findMenuViaBfs(listener, 3);
            if (m != null) {
                return m;
            }
        }
        return null;
    }

    private static Menu findMenuViaBfs(Object root, int maxDepth) {
        IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
        Deque<Object[]> queue = new ArrayDeque<>();
        queue.add(new Object[] { root, 0 });
        visited.put(root, Boolean.TRUE);
        int count = 0;
        while (!queue.isEmpty() && count < 120) {
            Object[] curPair = queue.removeFirst();
            Object cur = curPair[0];
            int depth = (Integer) curPair[1];
            count++;
            if (cur instanceof Menu) {
                return (Menu) cur;
            }
            for (Method m : cur.getClass().getMethods()) {
                if (m.getParameterCount() == 0
                        && Menu.class.isAssignableFrom(m.getReturnType())
                        && m.getDeclaringClass() != Object.class) {
                    try {
                        Object res = m.invoke(cur);
                        if (res instanceof Menu) {
                            return (Menu) res;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (depth >= maxDepth) {
                continue;
            }
            for (Class<?> c = cur.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                if (c.getName().startsWith("android.") || c.getName().startsWith("java.")) {
                    break;
                }
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object next = f.get(cur);
                        if (next != null && !visited.containsKey(next) && !shouldSkipBfsNode(next)) {
                            visited.put(next, Boolean.TRUE);
                            queue.addLast(new Object[] { next, depth + 1 });
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static Menu invokeGetMenu(Object actionMenuView) {
        try {
            Method getMenu = actionMenuView.getClass().getMethod("getMenu");
            Object res = getMenu.invoke(actionMenuView);
            return res instanceof Menu ? (Menu) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object findActionMenuPresenter(View acv) {
        for (Class<?> c = acv.getClass(); c != null && c != ViewGroup.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object candidate = f.get(acv);
                    if (candidate == null || candidate instanceof View || candidate instanceof Context) {
                        continue;
                    }
                    if (findInterfaceUpdateMenuView(candidate) != null) {
                        return candidate;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static void notifyMenuChanged(Object presenter, Menu menu) {
        boolean updated = false;
        if (presenter != null) {
            Method m = findInterfaceUpdateMenuView(presenter);
            if (m != null) {
                try {
                    m.invoke(presenter, true);
                    updated = true;
                } catch (Throwable ignored) {
                }
            }
        }
        if (!updated && menu != null) {
            for (Method m : menu.getClass().getDeclaredMethods()) {
                if (m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == boolean.class
                        && m.getReturnType() == void.class) {
                    try {
                        m.setAccessible(true);
                        m.invoke(menu, true);
                        break;
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    private static Method findInterfaceUpdateMenuView(Object presenter) {
        for (Class<?> c = presenter.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Class<?> iface : c.getInterfaces()) {
                // MenuPresenter interface declares updateMenuView(boolean) (deobfuscated or single void(boolean) method)
                List<Method> boolVoidMethods = new ArrayList<>();
                for (Method ifaceMethod : iface.getDeclaredMethods()) {
                    if (ifaceMethod.getParameterCount() == 1
                            && ifaceMethod.getParameterTypes()[0] == boolean.class
                            && ifaceMethod.getReturnType() == void.class) {
                        boolVoidMethods.add(ifaceMethod);
                    }
                }
                if (boolVoidMethods.size() == 1) {
                    try {
                        return presenter.getClass().getMethod(boolVoidMethods.get(0).getName(), boolean.class);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static void openChatSelectionDialog(Activity activity, View acv) {
        Collection<?> selected = extractSelectedMessages(activity, acv);
        if (selected == null || selected.isEmpty()) {
            openFullScreenRawJsonDialog(activity);
            return;
        }
        serializeAndShowDialog(activity, selected);
    }

    private static void serializeAndShowDialog(Activity activity, Collection<?> objects) {
        final File sandboxRoot = WaRuntime.get().getSandboxRoot();
        final List<Object> snapshot = new ArrayList<>(objects);
        final int count = snapshot.size();
        final String title = "Raw JSON (" + count + (count == 1 ? " msg)" : " msgs)");
        final String fileTag = activity.getClass().getSimpleName() + "_msg";
        new Thread(() -> {
            String initialJson = WaMessageJsonSerializer.serializeSelection(
                    snapshot, sandboxRoot, WaMessageJsonSerializer.SerializationOptions.DEFAULT);
            CharSequence preFormatted = WaRawJsonViewer.buildDisplayText(initialJson);
            activity.runOnUiThread(() -> WaRawJsonViewer.show(
                    activity,
                    title,
                    fileTag,
                    initialJson,
                    preFormatted,
                    opts -> WaMessageJsonSerializer.buildSelection(snapshot, sandboxRoot, opts)));
        }, "wa-msg-json").start();
    }

    public static void openFullScreenRawJsonDialog(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        final File sandboxRoot = WaRuntime.get().getSandboxRoot();
        final String screenSimple = activity.getClass().getSimpleName();
        final String title = "Raw JSON • " + screenSimple + " (Tela Completa)";
        final String fileTag = screenSimple + "_full";
        final org.json.JSONObject viewTreeDefault = WaMessageJsonSerializer.captureViewHierarchy(
                activity, WaMessageJsonSerializer.SerializationOptions.DEFAULT.maxViewNodes);
        final org.json.JSONObject viewTreeExpanded = WaMessageJsonSerializer.captureViewHierarchy(
                activity, WaMessageJsonSerializer.SerializationOptions.EXPANDED.maxViewNodes);
        final org.json.JSONObject viewTreeFull = WaMessageJsonSerializer.captureViewHierarchy(
                activity, WaMessageJsonSerializer.SerializationOptions.FULL.maxViewNodes);

        new Thread(() -> {
            String initialJson = WaMessageJsonSerializer.serializeFullActivity(
                    activity,
                    viewTreeDefault,
                    sandboxRoot,
                    WaMessageJsonSerializer.SerializationOptions.DEFAULT);
            CharSequence preFormatted = WaRawJsonViewer.buildDisplayText(initialJson);
            activity.runOnUiThread(() -> WaRawJsonViewer.show(
                    activity,
                    title,
                    fileTag,
                    initialJson,
                    preFormatted,
                    opts -> WaMessageJsonSerializer.buildFullActivity(
                            activity,
                            opts == WaMessageJsonSerializer.SerializationOptions.FULL ? viewTreeFull
                                    : (opts != null && opts.expanded) ? viewTreeExpanded : viewTreeDefault,
                            sandboxRoot,
                            opts)));
        }, "wa-screen-json").start();
    }

    private static Collection<?> extractSelectedMessages(Activity activity, View acv) {
        // Strategy 1: ActionMode close-button listener -> callback/selection model BFS (no hardcoded names)
        Object listener = findCloseButtonListener(acv);
        if (listener != null) {
            Collection<?> res = findFMessageSelectionViaBfs(listener, 6);
            if (res != null && !res.isEmpty()) {
                return res;
            }
        }
        // Strategy 2: Activity-level BFS for ActionMode/Selection model
        Collection<?> fromAct = findFMessageSelectionViaBfs(activity, 4);
        if (fromAct != null && !fromAct.isEmpty()) {
            return fromAct;
        }
        // Strategy 3: Visually selected / highlighted row View scan inside ConversationListView / ListView
        return findSelectedRowMessagesFromList(activity);
    }

    private static Collection<?> findFMessageSelectionViaBfs(Object root, int maxDepth) {
        if (root == null) {
            return null;
        }
        IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
        Deque<Object[]> queue = new ArrayDeque<>();
        queue.add(new Object[] { root, 0 });
        visited.put(root, Boolean.TRUE);
        int inspected = 0;

        while (!queue.isEmpty() && inspected < MAX_BFS_NODES) {
            Object[] pair = queue.removeFirst();
            Object cur = pair[0];
            int depth = (Integer) pair[1];
            inspected++;

            Collection<?> hit = tryInvokeCollectionOfFMessages(cur);
            if (hit != null && !hit.isEmpty()) {
                return hit;
            }
            Collection<?> mapHit = tryExtractFMessageSelectionMap(cur);
            if (mapHit != null && !mapHit.isEmpty()) {
                return mapHit;
            }
            if (depth >= maxDepth) {
                continue;
            }

            if (cur instanceof Collection<?>) {
                enqueueCollectionElements((Collection<?>) cur, depth + 1, visited, queue);
                continue;
            }
            if (cur instanceof Map<?, ?>) {
                enqueueCollectionElements(((Map<?, ?>) cur).values(), depth + 1, visited, queue);
                continue;
            }
            if (cur instanceof Object[]) {
                Object[] arr = (Object[]) cur;
                int limit = Math.min(arr.length, 24);
                for (int i = 0; i < limit; i++) {
                    Object elem = arr[i];
                    if (elem != null && !visited.containsKey(elem) && !shouldSkipBfsNode(elem)) {
                        visited.put(elem, Boolean.TRUE);
                        queue.addLast(new Object[] { elem, depth + 1 });
                    }
                }
                continue;
            }

            for (Class<?> c = cur.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                String cName = c.getName();
                if (cName.startsWith("android.") || cName.startsWith("java.")) {
                    break;
                }
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object next = f.get(cur);
                        if (next == null || visited.containsKey(next) || shouldSkipBfsNode(next)) {
                            continue;
                        }
                        visited.put(next, Boolean.TRUE);
                        queue.addLast(new Object[] { next, depth + 1 });
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static void enqueueCollectionElements(
            Collection<?> col,
            int nextDepth,
            IdentityHashMap<Object, Boolean> visited,
            Deque<Object[]> queue) {
        int count = 0;
        try {
            for (Object elem : col) {
                if (count++ >= 24) {
                    break;
                }
                if (elem != null && !visited.containsKey(elem) && !shouldSkipBfsNode(elem)) {
                    visited.put(elem, Boolean.TRUE);
                    queue.addLast(new Object[] { elem, nextDepth });
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Collection<?> tryInvokeCollectionOfFMessages(Object target) {
        if (target == null) {
            return null;
        }
        String clsName = target.getClass().getName();
        if (clsName.startsWith("android.") || clsName.startsWith("androidx.") || clsName.startsWith("java.")) {
            return null;
        }
        for (Method m : target.getClass().getMethods()) {
            if (m.getParameterCount() != 0
                    || m.getDeclaringClass() == Object.class
                    || !Collection.class.isAssignableFrom(m.getReturnType())) {
                continue;
            }
            try {
                Object res = m.invoke(target);
                if (res instanceof Collection<?>) {
                    Collection<?> col = (Collection<?>) res;
                    if (!col.isEmpty() && col.size() <= 100) {
                        for (Object elem : col) {
                            if (WaMessageJsonSerializer.isLikelyFMessage(elem)) {
                                return col;
                            }
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Collection<?> tryExtractFMessageSelectionMap(Object target) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String cName = c.getName();
            if (cName.startsWith("android.") || cName.startsWith("androidx.") || cName.startsWith("java.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !Map.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(target);
                    if (val instanceof Map<?, ?>) {
                        Map<?, ?> map = (Map<?, ?>) val;
                        if (!map.isEmpty() && map.size() <= 50) {
                            Object firstVal = map.values().iterator().next();
                            if (WaMessageJsonSerializer.isLikelyFMessage(firstVal)) {
                                return map.values();
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Collection<?> findSelectedRowMessagesFromList(Activity activity) {
        Window w = activity.getWindow();
        View root = w != null ? w.getDecorView() : null;
        if (root == null) {
            return null;
        }
        List<AdapterView<?>> lists = new ArrayList<>();
        collectAdapterViews(root, lists);
        List<Object> results = new ArrayList<>();
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();

        for (AdapterView<?> av : lists) {
            int count = av.getChildCount();
            for (int i = 0; i < count; i++) {
                View row = av.getChildAt(i);
                if (!isVisuallySelectedRow(row)) {
                    continue;
                }
                Object msg = findFMessageInRowOrAdapter(av, row);
                if (msg != null && !seen.containsKey(msg)) {
                    seen.put(msg, Boolean.TRUE);
                    results.add(msg);
                }
            }
        }
        return results;
    }

    private static void collectAdapterViews(View v, List<AdapterView<?>> out) {
        if (v instanceof AdapterView<?>) {
            out.add((AdapterView<?>) v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectAdapterViews(vg.getChildAt(i), out);
            }
        }
    }

    private static boolean isVisuallySelectedRow(View row) {
        if (row == null) {
            return false;
        }
        if (row.isSelected() || row.isActivated()) {
            return true;
        }
        Drawable bg = row.getBackground();
        if (bg instanceof ColorDrawable && Color.alpha(((ColorDrawable) bg).getColor()) > 0) {
            return true;
        }
        if (row instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) row;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View child = vg.getChildAt(i);
                if (child.isSelected() || child.isActivated()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object findFMessageInRowOrAdapter(AdapterView<?> av, View row) {
        try {
            int pos = av.getPositionForView(row);
            Adapter adapter = av.getAdapter();
            if (adapter != null && pos >= 0 && pos < adapter.getCount()) {
                Object item = adapter.getItem(pos);
                if (WaMessageJsonSerializer.isLikelyFMessage(item)) {
                    return item;
                }
            }
        } catch (Throwable ignored) {
        }
        for (Class<?> c = row.getClass(); c != null && c != ViewGroup.class; c = c.getSuperclass()) {
            String cName = c.getName();
            if (cName.startsWith("android.") || cName.startsWith("androidx.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(row);
                    if (WaMessageJsonSerializer.isLikelyFMessage(val)) {
                        return val;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Object findCloseButtonListener(View acv) {
        for (Field f : acv.getClass().getDeclaredFields()) {
            try {
                f.setAccessible(true);
                Object val = f.get(acv);
                if (val instanceof View && val != acv && !(AMV_CLASS.equals(val.getClass().getName()))) {
                    View.OnClickListener l = readOnClickListener((View) val);
                    if (l != null) {
                        return l;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (acv instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) acv;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View.OnClickListener l = readOnClickListener(vg.getChildAt(i));
                if (l != null) {
                    return l;
                }
            }
        }
        return null;
    }

    // =========================================================================
    // Part B: StatusPlaybackActivity ("..." -> PopupMenu injection + FMessage)
    // =========================================================================

    private static void attachToStatusPlayback(Activity activity, View decor) {
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        ViewTreeObserver vto = decor.getViewTreeObserver();
        vto.addOnGlobalLayoutListener(() -> {
            Activity act = actRef.get();
            if (act == null || act.isFinishing() || act.isDestroyed()) {
                return;
            }
            hookStatusOverflowButtons(act, decor);
        });
        vto.addOnWindowFocusChangeListener(hasFocus -> {
            if (hasFocus) {
                return;
            }
            Activity act = actRef.get();
            if (act == null || act.isFinishing() || act.isDestroyed()) {
                return;
            }
            final Runnable onRawJsonClick = () -> openStatusRawJsonDialog(act);
            injectIntoOpenPopupMenu(act, onRawJsonClick);
            decor.post(() -> injectIntoOpenPopupMenu(act, onRawJsonClick));
            decor.postDelayed(() -> injectIntoOpenPopupMenu(act, onRawJsonClick), 60L);
        });
        decor.post(() -> hookStatusOverflowButtons(activity, decor));
    }

    private static void hookStatusOverflowButtons(Activity activity, View root) {
        try {
            int menuId = root.getResources().getIdentifier("menu", "id", WaPackageLocator.TARGET_PACKAGE);
            if (menuId == 0) {
                return;
            }
            List<View> candidates = new ArrayList<>();
            collectViewsWithId(root, menuId, candidates);
            for (View menuBtn : candidates) {
                if (!menuBtn.isShown()) {
                    continue;
                }
                View.OnClickListener orig = readOnClickListener(menuBtn);
                if (orig == null || sWrappedStatusListeners.containsKey(orig)) {
                    continue;
                }
                final Runnable onRawJsonClick = () -> openStatusRawJsonDialog(activity);
                View.OnClickListener wrapped = v -> {
                    orig.onClick(v);
                    injectIntoOpenPopupMenu(activity, onRawJsonClick);
                    v.post(() -> injectIntoOpenPopupMenu(activity, onRawJsonClick));
                    v.postDelayed(() -> injectIntoOpenPopupMenu(activity, onRawJsonClick), 90L);
                };
                sWrappedStatusListeners.put(wrapped, Boolean.TRUE);
                sWrappedStatusListeners.put(orig, Boolean.TRUE);
                menuBtn.setOnClickListener(wrapped);
            }
        } catch (Throwable t) {
            Log.w(TAG, "[WaMessageInspectorHook] hookStatusOverflowButtons WARN: " + t);
        }
    }

    private static void collectViewsWithId(View view, int targetId, List<View> out) {
        if (view.getId() == targetId) {
            out.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectViewsWithId(vg.getChildAt(i), targetId, out);
            }
        }
    }

    @SuppressWarnings({"PrivateApi", "unchecked"})
    private static void injectIntoOpenPopupMenu(Activity activity, Runnable onRawJsonClick) {
        try {
            Class<?> wmgCls = Class.forName("android.view.WindowManagerGlobal");
            Method getInst = wmgCls.getDeclaredMethod("getInstance");
            getInst.setAccessible(true);
            Object wmg = getInst.invoke(null);
            Field mViewsField = wmgCls.getDeclaredField("mViews");
            mViewsField.setAccessible(true);
            Object viewsObj = mViewsField.get(wmg);
            if (!(viewsObj instanceof List<?>)) {
                return;
            }
            List<View> rootViews = (List<View>) viewsObj;
            View activityDecor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;

            for (int i = rootViews.size() - 1; i >= 0; i--) {
                View popupRoot = rootViews.get(i);
                if (popupRoot == null || popupRoot == activityDecor || !popupRoot.isShown()) {
                    continue;
                }
                ListView listView = findFirstListView(popupRoot);
                if (listView == null) {
                    continue;
                }
                Adapter adapter = listView.getAdapter();
                while (adapter instanceof HeaderViewListAdapter) {
                    adapter = ((HeaderViewListAdapter) adapter).getWrappedAdapter();
                }
                if (adapter == null) {
                    continue;
                }
                Menu menu = findMenuFieldInObject(adapter);
                if (menu == null) {
                    continue;
                }
                MenuItem existing = menu.findItem(WA_MENU_RAW_JSON_ID);
                if (existing == null) {
                    MenuItem item = menu.add(Menu.NONE, WA_MENU_RAW_JSON_ID, 99999, RAW_JSON_TITLE);
                    enforceNeverActionFlag(item);
                    item.setOnMenuItemClickListener(mi -> {
                        onRawJsonClick.run();
                        return true;
                    });
                    notifyPopupAdapterChanged(menu, adapter, listView);
                    Log.i(TAG, "[WaMessageInspectorHook] injected Raw JSON into popup menu");
                } else {
                    enforceNeverActionFlag(existing);
                    existing.setVisible(true);
                    existing.setEnabled(true);
                    existing.setOnMenuItemClickListener(mi -> {
                        onRawJsonClick.run();
                        return true;
                    });
                    notifyPopupAdapterChanged(menu, adapter, listView);
                }
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "[WaMessageInspectorHook] injectIntoOpenPopupMenu WARN: " + t);
        }
    }

    private static void notifyPopupAdapterChanged(Menu menu, Adapter adapter, ListView listView) {
        // Recompute MenuBuilder non-action items so AndroidX MenuAdapter (overflow-only mode) sees the item.
        try {
            Method flagMethod = menu.getClass().getMethod("flagActionItems");
            flagMethod.invoke(menu);
        } catch (Throwable ignored) {
        }
        if (adapter instanceof BaseAdapter) {
            ((BaseAdapter) adapter).notifyDataSetChanged();
        }
        listView.requestLayout();
    }

    private static Menu findMenuFieldInObject(Object target) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(target);
                    if (val instanceof Menu) {
                        return (Menu) val;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static ListView findFirstListView(View v) {
        if (v instanceof ListView) {
            return (ListView) v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ListView found = findFirstListView(vg.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void openStatusRawJsonDialog(Activity activity) {
        Object statusObj = extractCurrentStatusObject(activity);
        if (statusObj == null) {
            Log.w(TAG, "[WaMessageInspectorHook] Status object not found, falling back to full-screen dump");
            openFullScreenRawJsonDialog(activity);
            return;
        }
        Log.i(TAG, "[WaMessageInspectorHook] Status object found: " + statusObj.getClass().getName());
        serializeAndShowDialog(activity, Collections.singletonList(statusObj));
    }

    public static List<Object> collectAllSupportFragments(Activity activity) {
        List<Object> allFrags = new ArrayList<>();
        if (activity == null) {
            return allFrags;
        }
        try {
            Class<?> fragBaseCls = Class.forName(
                    "androidx.fragment.app.Fragment",
                    false,
                    activity.getClass().getClassLoader());
            collectFragmentsRecursive(
                    activity,
                    fragBaseCls,
                    new IdentityHashMap<>(),
                    new IdentityHashMap<>(),
                    null,
                    allFrags);
        } catch (Throwable ignored) {
        }
        return allFrags;
    }

    public static Object readFieldInHierarchyPublic(Object target, String fieldName) {
        return target != null ? readFieldInHierarchy(target, fieldName) : null;
    }

    private static Object extractCurrentStatusObject(Activity activity) {
        // 1. Find active StatusPlayback*Fragment via unobfuscated Fragment/FragmentManager fields.
        List<Object> statusFrags = new ArrayList<>();
        try {
            Class<?> fragBaseCls = Class.forName(
                    "androidx.fragment.app.Fragment",
                    false,
                    activity.getClass().getClassLoader());
            collectStatusPlaybackFragments(
                    activity,
                    fragBaseCls,
                    new IdentityHashMap<>(),
                    new IdentityHashMap<>(),
                    statusFrags);
        } catch (Throwable ignored) {
        }
        Object activeFrag = pickActiveStatusPlaybackFragment(activity, statusFrags);
        Log.i(TAG, "[WaMessageInspectorHook] statusFrags=" + statusFrags.size()
                + " active=" + (activeFrag != null ? activeFrag.getClass().getName() : "null"));

        if (activeFrag != null) {
            Object fromActiveFrag = findStatusObjectInFragmentFields(activeFrag);
            if (fromActiveFrag != null) {
                return fromActiveFrag;
            }
        }
        // Fallback: check any collected StatusPlayback fragment before broad traversal.
        for (Object frag : statusFrags) {
            if (frag == activeFrag) {
                continue;
            }
            Object hit = findStatusObjectInFragmentFields(frag);
            if (hit != null) {
                return hit;
            }
        }

        // 2. Check visible Views (holds playing status page view/tag holders).
        Window w = activity.getWindow();
        View decor = w != null ? w.getDecorView() : null;
        if (decor != null) {
            Object fromVisiblePage = findStatusFMessageInVisibleViews(decor);
            if (fromVisiblePage != null) {
                return fromVisiblePage;
            }
        }

        // 3. Fall back to bounded BFS on the active fragment or Activity.
        if (activeFrag != null) {
            Object fromFragBfs = findSingleFMessageViaBfs(activeFrag, 4);
            if (fromFragBfs != null) {
                return fromFragBfs;
            }
        }
        return findSingleFMessageViaBfs(activity, 4);
    }

    private static void collectStatusPlaybackFragments(
            Object host,
            Class<?> fragBaseCls,
            IdentityHashMap<Object, Boolean> seenFms,
            IdentityHashMap<Object, Boolean> seenFrags,
            List<Object> out) {
        collectFragmentsRecursive(host, fragBaseCls, seenFms, seenFrags, "StatusPlayback", out);
    }

    private static void collectFragmentsRecursive(
            Object host,
            Class<?> fragBaseCls,
            IdentityHashMap<Object, Boolean> seenFms,
            IdentityHashMap<Object, Boolean> seenFrags,
            String requiredNameSubstring,
            List<Object> out) {
        if (host == null) {
            return;
        }
        Object fm = resolveFragmentManager(host);
        if (fm == null || seenFms.containsKey(fm)) {
            return;
        }
        seenFms.put(fm, Boolean.TRUE);

        List<Object> found = new ArrayList<>();
        collectFragmentsFromManagerNode(fm, 0, fragBaseCls, new IdentityHashMap<>(), found);
        for (Object frag : found) {
            if (frag == null || seenFrags.containsKey(frag)) {
                continue;
            }
            seenFrags.put(frag, Boolean.TRUE);
            if (requiredNameSubstring == null || frag.getClass().getName().contains(requiredNameSubstring)) {
                out.add(frag);
            }
            collectFragmentsRecursive(frag, fragBaseCls, seenFms, seenFrags, requiredNameSubstring, out);
        }
    }

    private static Object resolveFragmentManager(Object host) {
        if (host instanceof Activity) {
            try {
                Method m = host.getClass().getMethod("getSupportFragmentManager");
                return m.invoke(host);
            } catch (Throwable ignored) {
                return null;
            }
        }
        Object childFm = readFieldInHierarchy(host, "mChildFragmentManager");
        if (childFm != null) {
            return childFm;
        }
        try {
            Method m = host.getClass().getMethod("getChildFragmentManager");
            return m.invoke(host);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void collectFragmentsFromManagerNode(
            Object node,
            int depth,
            Class<?> fragBaseCls,
            IdentityHashMap<Object, Boolean> visited,
            List<Object> out) {
        if (node == null || visited.containsKey(node)) {
            return;
        }
        visited.put(node, Boolean.TRUE);

        if (fragBaseCls.isInstance(node)) {
            out.add(node);
            return;
        }
        if (depth >= 3) {
            return;
        }
        if (node instanceof Collection<?>) {
            int count = 0;
            try {
                for (Object item : (Collection<?>) node) {
                    if (count++ >= 64) {
                        break;
                    }
                    collectFragmentsFromManagerNode(item, depth + 1, fragBaseCls, visited, out);
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if (node instanceof Map<?, ?>) {
            int count = 0;
            try {
                for (Object val : ((Map<?, ?>) node).values()) {
                    if (count++ >= 64) {
                        break;
                    }
                    collectFragmentsFromManagerNode(val, depth + 1, fragBaseCls, visited, out);
                }
            } catch (Throwable ignored) {
            }
            return;
        }
        if (node instanceof Object[]) {
            Object[] arr = (Object[]) node;
            int limit = Math.min(arr.length, 64);
            for (int i = 0; i < limit; i++) {
                collectFragmentsFromManagerNode(arr[i], depth + 1, fragBaseCls, visited, out);
            }
            return;
        }
        if (shouldSkipBfsNode(node)) {
            return;
        }
        // Only walk manager / store helper objects at depth <= 2
        if (depth >= 2) {
            return;
        }
        for (Class<?> c = node.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String cName = c.getName();
            if (cName.startsWith("android.") || cName.startsWith("java.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object next = f.get(node);
                    if (next == null || visited.containsKey(next)) {
                        continue;
                    }
                    if (fragBaseCls.isInstance(next)) {
                        out.add(next);
                        continue;
                    }
                    if (next instanceof Collection<?>
                            || next instanceof Map<?, ?>
                            || next instanceof Object[]
                            || !shouldSkipBfsNode(next)) {
                        collectFragmentsFromManagerNode(next, depth + 1, fragBaseCls, visited, out);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Object pickActiveStatusPlaybackFragment(Activity activity, List<Object> frags) {
        if (frags.isEmpty()) {
            return null;
        }
        int halfScreenWidth = activity.getResources().getDisplayMetrics().widthPixels / 2;
        Object visibleFallback = null;
        for (Object frag : frags) {
            boolean userVisible = readFragmentUserVisibleHint(frag);
            View fragView = invokeFragmentGetView(frag);
            boolean coversScreen = false;
            if (fragView != null && fragView.isShown()) {
                Rect rect = new Rect();
                if (fragView.getGlobalVisibleRect(rect) && rect.width() > halfScreenWidth) {
                    coversScreen = true;
                }
            }
            if (userVisible && coversScreen) {
                return frag;
            }
            if (visibleFallback == null && (coversScreen || userVisible)) {
                visibleFallback = frag;
            }
        }
        return visibleFallback != null ? visibleFallback : frags.get(0);
    }

    private static boolean readFragmentUserVisibleHint(Object frag) {
        Object fieldVal = readFieldInHierarchy(frag, "mUserVisibleHint");
        if (fieldVal instanceof Boolean) {
            return (Boolean) fieldVal;
        }
        try {
            Method m = frag.getClass().getMethod("getUserVisibleHint");
            Object res = m.invoke(frag);
            return res instanceof Boolean && (Boolean) res;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static View invokeFragmentGetView(Object frag) {
        Object fieldVal = readFieldInHierarchy(frag, "mView");
        if (fieldVal instanceof View) {
            return (View) fieldVal;
        }
        try {
            Method getView = frag.getClass().getMethod("getView");
            Object res = getView.invoke(frag);
            return res instanceof View ? (View) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readFieldInHierarchy(Object target, String fieldName) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Object findStatusObjectInFragmentFields(Object frag) {
        View fragView = invokeFragmentGetView(frag);
        for (Class<?> c = frag.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String cName = c.getName();
            if (cName.startsWith("android.") || cName.startsWith("androidx.") || cName.startsWith("java.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(frag);
                    if (val instanceof List<?>) {
                        List<?> list = (List<?>) val;
                        if (list.isEmpty()) {
                            continue;
                        }
                        Object firstMatch = firstLikelyMessage(list);
                        if (firstMatch != null) {
                            int idx = resolveActiveStatusIndex(frag, fragView, list.size());
                            if (idx >= 0 && idx < list.size()) {
                                Object indexed = list.get(idx);
                                if (WaMessageJsonSerializer.isLikelyFMessage(indexed)) {
                                    return indexed;
                                }
                            }
                            return firstMatch;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        // Second pass: direct non-List fields on the fragment.
        return scanDirectFieldsForFMessage(frag);
    }

    private static Object firstLikelyMessage(List<?> list) {
        for (Object elem : list) {
            if (WaMessageJsonSerializer.isLikelyFMessage(elem)) {
                return elem;
            }
        }
        return null;
    }

    private static int resolveActiveStatusIndex(Object frag, View fragView, int listSize) {
        if (listSize <= 1) {
            return 0;
        }
        if (fragView != null) {
            View progressView = findViewByClassName(
                    fragView,
                    "com.whatsapp.status.playback.widget.StatusPlaybackProgressView");
            if (progressView != null) {
                int idx = findIndexFromProgressView(progressView, listSize);
                if (idx >= 0) {
                    return idx;
                }
            }
        }
        // Fallback: inspect fragment int fields bounded to [0, listSize).
        for (Class<?> c = frag.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String cName = c.getName();
            if (cName.startsWith("android.") || cName.startsWith("androidx.") || cName.startsWith("java.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != int.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    int v = f.getInt(frag);
                    if (v > 0 && v < listSize) {
                        return v;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return 0;
    }

    private static int findIndexFromProgressView(View progressView, int listSize) {
        boolean sawCountMatch = false;
        int candidatePos = -1;
        for (Class<?> c = progressView.getClass(); c != null && c != View.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != int.class) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    int val = f.getInt(progressView);
                    if (val == listSize) {
                        sawCountMatch = true;
                    } else if (val >= 0 && val < listSize && candidatePos < 0) {
                        candidatePos = val;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return (sawCountMatch && candidatePos >= 0) ? candidatePos : -1;
    }

    private static Object findStatusFMessageInVisibleViews(View view) {
        if (view == null || !view.isShown()) {
            return null;
        }
        Object tag = view.getTag();
        if (tag != null) {
            if (WaMessageJsonSerializer.isLikelyFMessage(tag)) {
                return tag;
            }
            Object tagHit = findSingleFMessageViaBfs(tag, 3);
            if (tagHit != null) {
                return tagHit;
            }
        }
        String clsName = view.getClass().getName();
        if (!clsName.startsWith("android.") && !clsName.startsWith("androidx.")) {
            Object hit = scanDirectFieldsForFMessage(view);
            if (hit != null) {
                return hit;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                Object found = findStatusFMessageInVisibleViews(vg.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static Object scanDirectFieldsForFMessage(Object target) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String cName = c.getName();
            if (cName.startsWith("android.") || cName.startsWith("androidx.") || cName.startsWith("java.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(target);
                    if (WaMessageJsonSerializer.isLikelyFMessage(val)) {
                        return val;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Object findSingleFMessageViaBfs(Object root, int maxDepth) {
        IdentityHashMap<Object, Boolean> visited = new IdentityHashMap<>();
        Deque<Object[]> queue = new ArrayDeque<>();
        queue.add(new Object[] { root, 0 });
        visited.put(root, Boolean.TRUE);
        int inspected = 0;

        while (!queue.isEmpty() && inspected < MAX_BFS_NODES) {
            Object[] pair = queue.removeFirst();
            Object cur = pair[0];
            int depth = (Integer) pair[1];
            inspected++;

            if (cur != root && WaMessageJsonSerializer.isLikelyFMessage(cur)) {
                return cur;
            }
            if (depth >= maxDepth) {
                continue;
            }

            if (cur instanceof Collection<?>) {
                enqueueCollectionElements((Collection<?>) cur, depth + 1, visited, queue);
                continue;
            }
            if (cur instanceof Map<?, ?>) {
                enqueueCollectionElements(((Map<?, ?>) cur).values(), depth + 1, visited, queue);
                continue;
            }
            if (cur instanceof Object[]) {
                Object[] arr = (Object[]) cur;
                int limit = Math.min(arr.length, 24);
                for (int i = 0; i < limit; i++) {
                    Object elem = arr[i];
                    if (elem != null && !visited.containsKey(elem) && !shouldSkipBfsNode(elem)) {
                        visited.put(elem, Boolean.TRUE);
                        queue.addLast(new Object[] { elem, depth + 1 });
                    }
                }
                continue;
            }

            for (Class<?> c = cur.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                String cName = c.getName();
                if (cName.startsWith("android.") || cName.startsWith("java.")) {
                    break;
                }
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object next = f.get(cur);
                        if (next == null || visited.containsKey(next) || shouldSkipBfsNode(next)) {
                            continue;
                        }
                        visited.put(next, Boolean.TRUE);
                        queue.addLast(new Object[] { next, depth + 1 });
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    // =========================================================================
    // Shared UI Helpers
    // =========================================================================

    @SuppressWarnings({"JavaReflectionMemberAccess", "DiscouragedPrivateApi"})
    private static View.OnClickListener readOnClickListener(View view) {
        if (view == null) {
            return null;
        }
        try {
            Field liField = View.class.getDeclaredField("mListenerInfo");
            liField.setAccessible(true);
            Object li = liField.get(view);
            if (li == null) {
                return null;
            }
            Field clickField = li.getClass().getDeclaredField("mOnClickListener");
            clickField.setAccessible(true);
            Object l = clickField.get(li);
            return l instanceof View.OnClickListener ? (View.OnClickListener) l : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean shouldSkipBfsNode(Object obj) {
        String name = obj.getClass().getName();
        return obj instanceof CharSequence
                || obj instanceof Number
                || obj instanceof Boolean
                || obj instanceof Class<?>
                || obj instanceof ClassLoader
                || obj instanceof Context
                || obj instanceof View
                || name.startsWith("java.lang.");
    }

    private static View findViewByClassName(View root, String targetClassName) {
        if (root == null) {
            return null;
        }
        if (targetClassName.equals(root.getClass().getName())) {
            return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findViewByClassName(vg.getChildAt(i), targetClassName);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
