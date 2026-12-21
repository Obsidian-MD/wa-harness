package com.wa.mods.inspector;

import android.app.Activity;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/** The bubble's "Regras": the rules that apply to this screen, as rule rows in a {@link Sheet}. */
final class RulesSheet {
    private final Activity activity;
    private final Sheet sheet;
    private final String screen;
    private LinearLayout list;
    private android.widget.TextView count;

    RulesSheet(Activity activity) {
        this.activity = activity;
        this.screen = activity.getClass().getSimpleName();
        this.sheet = new Sheet(activity, "rules", "pal", () -> "Regras desta tela · " + rules().size());
    }

    private List<Rule> rules() {
        List<Rule> out = new ArrayList<>();
        for (Rule r : RuleEngine.userRules()) if ("*".equals(r.screen) || screen.equals(r.screen)) out.add(r);
        return out;
    }

    void show() {
        Activity c = activity;
        LinearLayout head = Ui.row(c, 0, 16);
        head.setGravity(Gravity.BOTTOM);
        head.setPadding(Ui.m(c, 16), Ui.m(c, 12), Ui.m(c, 16), Ui.m(c, 8));
        android.widget.TextView title = Ui.medium(c, "Regras desta tela", Ui.TEXT, 14);
        title.setLayoutParams(Ui.fill(1));
        head.addView(title);
        count = Ui.text(c, "", Ui.MUTED, 11);
        head.addView(count);
        sheet.body.addView(head);

        ScrollView scroll = new ScrollView(c);
        list = Ui.column(c);
        scroll.addView(list);
        sheet.body.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        render();
        sheet.show(Sheet.HALF);
    }

    private void render() {
        list.removeAllViews();
        List<Rule> rules = rules();
        count.setText(String.valueOf(rules.size()));
        RuleRows.Palette pal = new RuleRows.Palette(true);
        for (Rule r : rules) list.addView(RuleRows.build(activity, r, "", pal, activity, this::refresh));
        if (rules.isEmpty()) list.addView(InspectorSheet.empty(activity, "Nenhuma regra nesta tela."));
    }

    private void refresh() {
        RuleEngine.applyToActivity(activity);
        render();
    }
}
