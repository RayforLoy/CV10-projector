// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

import java.util.function.Consumer;

final class EyePositionEditor {
    private final Activity activity;
    private final Consumer<EyePositionCalibration.Setup> preview;
    private EyePositionCalibration field;
    private final Button[] points = new Button[EyePositionCalibration.POINTS];
    private final TextView[] readouts = new TextView[2];
    private final SeekBar[] sliders = new SeekBar[2];
    private final TextView selection;
    private final AlertDialog dialog;
    private int eye, point = EyePositionCalibration.CENTER + EyePositionCalibration.SIDE / 2;

    EyePositionEditor(Activity activity, EyePositionCalibration.Setup saved,
                      Consumer<EyePositionCalibration.Setup> preview,
                      Consumer<EyePositionCalibration.Setup> save, Runnable close) {
        this.activity = activity;
        this.preview = preview;
        field = saved.field();

        ScrollView scroll = new ScrollView(activity);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(8), dp(20), dp(4));
        scroll.addView(body);
        TextView instruction = text("两眼镜像联动。点选控制点，观察镜片里的黄色标记。正值向右、向下，中心固定。");
        body.addView(instruction);

        RadioGroup eyes = new RadioGroup(activity);
        eyes.setOrientation(LinearLayout.HORIZONTAL);
        RadioButton left = eyeButton("预览左眼");
        RadioButton right = eyeButton("预览右眼");
        eyes.addView(left, new RadioGroup.LayoutParams(0, dp(44), 1));
        eyes.addView(right, new RadioGroup.LayoutParams(0, dp(44), 1));
        eyes.check(left.getId());
        eyes.setOnCheckedChangeListener((group, id) -> {
            eye = id == right.getId() ? 1 : 0;
            point = EyePositionCalibration.mirrorPoint(point);
            updatePreview();
        });
        body.addView(eyes);
        body.addView(pointGrid());

        selection = text("");
        body.addView(selection);
        addSlider(body, 0, "横向偏移");
        addSlider(body, 1, "纵向偏移");
        Button reset = new Button(activity);
        reset.setText("重置校准");
        reset.setOnClickListener(view -> {
            field = EyePositionCalibration.EMPTY;
            updatePreview();
        });
        body.addView(reset);
        body.addView(text("保存同时将双眼水平补偿和鼻侧梯形补偿归零。"));

        dialog = new AlertDialog.Builder(activity).setTitle("静态眼位校准").setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("保存", (d, item) -> save.accept(setup()))
                .create();
        dialog.setOnDismissListener(d -> close.run());
    }

    void show() {
        dialog.show();
        updatePreview();
    }

    void dismiss() { dialog.dismiss(); }

    private RadioButton eyeButton(String label) {
        RadioButton button = new RadioButton(activity);
        button.setText(label);
        button.setId(View.generateViewId());
        return button;
    }

    private TableLayout pointGrid() {
        TableLayout table = new TableLayout(activity);
        int side = EyePositionCalibration.SIDE;
        for (int row = 0; row < side; row++) {
            TableRow line = new TableRow(activity);
            for (int column = 0; column < side; column++) {
                int index = row * side + column;
                Button button = new Button(activity);
                button.setMinWidth(0);
                button.setMinimumWidth(0);
                button.setPadding(0, 0, 0, 0);
                button.setContentDescription(index == EyePositionCalibration.CENTER ? "固定中心点"
                        : "第 " + (row + 1) + " 行，第 " + (column + 1) + " 列");
                button.setOnClickListener(view -> {
                    point = index;
                    updatePreview();
                });
                points[index] = button;
                line.addView(button, new TableRow.LayoutParams(0, dp(44), 1));
            }
            table.addView(line, new TableLayout.LayoutParams(-1, -2));
        }
        return table;
    }

    private void addSlider(LinearLayout body, int axis, String label) {
        TextView readout = text("");
        readouts[axis] = readout;
        body.addView(readout);
        SeekBar slider = new SeekBar(activity);
        slider.setMin(-EyePositionCalibration.MAX_OFFSET);
        slider.setMax(EyePositionCalibration.MAX_OFFSET);
        slider.setContentDescription(label);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                field = field.withOffset(leftEyePoint(point), axis, reflectOffset(axis, value));
                updatePreview();
            }
        });
        sliders[axis] = slider;
        body.addView(slider, new LinearLayout.LayoutParams(-1, dp(42)));
    }

    private void updatePreview() {
        for (int i = 0; i < points.length; i++) {
            Button button = points[i];
            boolean selected = point == i;
            int sourcePoint = leftEyePoint(i);
            boolean adjusted = field.offset(sourcePoint, 0) != 0 || field.offset(sourcePoint, 1) != 0;
            button.setSelected(selected);
            button.setText(i == EyePositionCalibration.CENTER ? "＋" : adjusted ? "◆" : "•");
            button.setBackgroundTintList(ColorStateList.valueOf(activity.getColor(
                    selected ? R.color.projector_accent : R.color.projector_control)));
            button.setTextColor(activity.getColor(selected ? R.color.projector_background : R.color.projector_text));
        }
        selection.setText(point == EyePositionCalibration.CENTER ? "中心参考点"
                : activity.getString(R.string.eye_position_control_point,
                        1 + point / EyePositionCalibration.SIDE, 1 + point % EyePositionCalibration.SIDE));
        for (int axis = 0; axis < sliders.length; axis++) {
            int offset = reflectOffset(axis, field.offset(leftEyePoint(point), axis));
            String value = activity.getString(R.string.eye_offset_percent, offset / 10.0);
            sliders[axis].setEnabled(point != EyePositionCalibration.CENTER);
            sliders[axis].setProgress(offset);
            sliders[axis].setStateDescription(value);
            readouts[axis].setText(activity.getString(R.string.eye_position_axis_value,
                    sliders[axis].getContentDescription(), value));
        }
        preview.accept(setup());
    }

    private EyePositionCalibration.Setup setup() {
        return new EyePositionCalibration.Setup(field, eye, point);
    }

    private int leftEyePoint(int displayed) {
        return eye == 0 ? displayed : EyePositionCalibration.mirrorPoint(displayed);
    }

    private int reflectOffset(int axis, int value) { return eye == 1 && axis == 0 ? -value : value; }

    private TextView text(String content) {
        TextView view = new TextView(activity);
        view.setText(content);
        view.setTextSize(14);
        view.setTextColor(activity.getColor(R.color.projector_text));
        return view;
    }

    private int dp(int size) { return Math.round(activity.getResources().getDisplayMetrics().density * size); }
}
