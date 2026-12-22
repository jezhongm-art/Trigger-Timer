package com.example.trigger_timer.ui;

import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.cardview.widget.CardView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.manager.MealRepository;
import com.example.trigger_timer.model.DailyNutritionSummary;
import com.example.trigger_timer.model.MealRecord;
import com.example.trigger_timer.ui.adapter.CalendarDayAdapter;
import com.example.trigger_timer.ui.adapter.MealRecordAdapter;
import com.example.trigger_timer.ui.dialog.MealEditDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Activity displaying the monthly meal records calendar and daily nutrition aggregation.
 */
public class NutritionCalendarActivity extends BaseTriggerActivity implements
        CalendarDayAdapter.OnDayClickListener,
        MealRecordAdapter.OnMealActionListener,
        MealRepository.MealChangeListener {

    private ImageView btnBack;
    private MaterialButton btnJumpToday;
    private ImageView btnAddMealManual;
    private ImageView btnPrevMonth;
    private TextView tvCurrentMonthYear;
    private ImageView btnNextMonth;
    private RecyclerView rvCalendarGrid;

    // Daily Summary
    private CardView cardDailySummary;
    private TextView tvSelectedDateHeader;
    private TextView tvTotalCalories;
    private TextView tvTotalProtein;
    private TextView tvTotalFat;
    private TextView tvTotalCarbs;
    private TextView tvDailySummaryNote;

    // Meals List
    private TextView tvDayMealsCountHeader;
    private MaterialButton btnAddMealInline;
    private RecyclerView rvMealsList;
    private LinearLayout layoutEmptyMeals;

    private MealRepository repository;
    private CalendarDayAdapter calendarAdapter;
    private MealRecordAdapter mealAdapter;

    private int currentYear;
    private int currentMonth; // 0-based
    private String selectedDateString;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_nutrition_calendar);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.layoutCalendarRoot), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        repository = MealRepository.getInstance(this);

        Calendar cal = Calendar.getInstance();
        currentYear = cal.get(Calendar.YEAR);
        currentMonth = cal.get(Calendar.MONTH);
        selectedDateString = MealRecord.formatDateString(System.currentTimeMillis());

        initViews();
        setupCalendarGrid();
        setupMealsList();
        setupListeners();

        loadMonthData();
        loadSelectedDateMeals();
    }

    @Override
    protected void onResume() {
        super.onResume();
        repository.addListener(this);
        loadMonthData();
        loadSelectedDateMeals();
    }

    @Override
    protected void onPause() {
        super.onPause();
        repository.removeListener(this);
    }

    private void initViews() {
        btnBack = findViewById(R.id.btnBack);
        btnJumpToday = findViewById(R.id.btnJumpToday);
        btnAddMealManual = findViewById(R.id.btnAddMealManual);
        btnPrevMonth = findViewById(R.id.btnPrevMonth);
        tvCurrentMonthYear = findViewById(R.id.tvCurrentMonthYear);
        btnNextMonth = findViewById(R.id.btnNextMonth);
        rvCalendarGrid = findViewById(R.id.rvCalendarGrid);

        cardDailySummary = findViewById(R.id.cardDailySummary);
        tvSelectedDateHeader = findViewById(R.id.tvSelectedDateHeader);
        tvTotalCalories = findViewById(R.id.tvTotalCalories);
        tvTotalProtein = findViewById(R.id.tvTotalProtein);
        tvTotalFat = findViewById(R.id.tvTotalFat);
        tvTotalCarbs = findViewById(R.id.tvTotalCarbs);
        tvDailySummaryNote = findViewById(R.id.tvDailySummaryNote);

        tvDayMealsCountHeader = findViewById(R.id.tvDayMealsCountHeader);
        btnAddMealInline = findViewById(R.id.btnAddMealInline);
        rvMealsList = findViewById(R.id.rvMealsList);
        layoutEmptyMeals = findViewById(R.id.layoutEmptyMeals);
    }

    private void setupCalendarGrid() {
        calendarAdapter = new CalendarDayAdapter(currentYear, currentMonth, selectedDateString, this);
        rvCalendarGrid.setLayoutManager(new GridLayoutManager(this, 7));
        rvCalendarGrid.setAdapter(calendarAdapter);
        updateMonthHeader();
    }

    private void setupMealsList() {
        mealAdapter = new MealRecordAdapter(this);
        rvMealsList.setLayoutManager(new LinearLayoutManager(this));
        rvMealsList.setAdapter(mealAdapter);
    }

    private void setupListeners() {
        btnBack.setOnClickListener(v -> finish());

        btnJumpToday.setOnClickListener(v -> {
            Calendar today = Calendar.getInstance();
            currentYear = today.get(Calendar.YEAR);
            currentMonth = today.get(Calendar.MONTH);
            selectedDateString = MealRecord.formatDateString(today.getTimeInMillis());
            calendarAdapter.setMonth(currentYear, currentMonth);
            calendarAdapter.setSelectedDate(selectedDateString);
            updateMonthHeader();
            loadMonthData();
            loadSelectedDateMeals();
        });

        btnPrevMonth.setOnClickListener(v -> {
            currentMonth--;
            if (currentMonth < 0) {
                currentMonth = 11;
                currentYear--;
            }
            calendarAdapter.setMonth(currentYear, currentMonth);
            updateMonthHeader();
            loadMonthData();
        });

        btnNextMonth.setOnClickListener(v -> {
            currentMonth++;
            if (currentMonth > 11) {
                currentMonth = 0;
                currentYear++;
            }
            calendarAdapter.setMonth(currentYear, currentMonth);
            updateMonthHeader();
            loadMonthData();
        });

        btnAddMealManual.setOnClickListener(v -> openAddMealDialog());
        btnAddMealInline.setOnClickListener(v -> openAddMealDialog());
    }

    private void updateMonthHeader() {
        tvCurrentMonthYear.setText(String.format(Locale.getDefault(), "%d年 %d月", currentYear, currentMonth + 1));
    }

    private void loadMonthData() {
        String prefix = String.format(Locale.US, "%04d-%02d", currentYear, currentMonth + 1);
        repository.getDatesWithMealsForMonth(prefix, dates -> {
            if (calendarAdapter != null) {
                calendarAdapter.setDatesWithMeals(dates);
            }
        });
    }

    private void loadSelectedDateMeals() {
        // Format Header Date
        try {
            SimpleDateFormat inFormat = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            Date d = inFormat.parse(selectedDateString);
            SimpleDateFormat outFormat = new SimpleDateFormat("yyyy年M月d日 (E)", Locale.JAPANESE);
            tvSelectedDateHeader.setText(outFormat.format(d) + " の食事合計");
        } catch (Exception e) {
            tvSelectedDateHeader.setText(selectedDateString + " の食事合計");
        }

        // Load Summary
        repository.getDailySummary(selectedDateString, summary -> {
            if (summary != null) {
                tvTotalCalories.setText(summary.getFormattedCalories());
                tvTotalProtein.setText(summary.getFormattedProtein());
                tvTotalFat.setText(summary.getFormattedFat());
                tvTotalCarbs.setText(summary.getFormattedCarbohydrates());

                if (summary.hasIncompleteData()) {
                    tvDailySummaryNote.setText("※一部の食事に栄養素未計算または推定不可の項目が含まれています。");
                    tvDailySummaryNote.setVisibility(View.VISIBLE);
                } else {
                    tvDailySummaryNote.setText("※AI推定値を含む合計です。");
                    tvDailySummaryNote.setVisibility(View.VISIBLE);
                }
            }
        });

        // Load Meals List
        repository.getMealRecordsForDate(selectedDateString, meals -> {
            if (meals == null || meals.isEmpty()) {
                mealAdapter.setMeals(null);
                rvMealsList.setVisibility(View.GONE);
                layoutEmptyMeals.setVisibility(View.VISIBLE);
                tvDayMealsCountHeader.setText("記録された食事 (0件)");
            } else {
                mealAdapter.setMeals(meals);
                rvMealsList.setVisibility(View.VISIBLE);
                layoutEmptyMeals.setVisibility(View.GONE);
                tvDayMealsCountHeader.setText("記録された食事 (" + meals.size() + "件)");
            }
        });
    }

    private void openAddMealDialog() {
        MealEditDialog dialog = new MealEditDialog(this, selectedDateString, null, record -> {
            loadMonthData();
            loadSelectedDateMeals();
        });
        dialog.show();
    }

    // ─── CalendarDayAdapter.OnDayClickListener ───

    @Override
    public void onDayClick(String dateString) {
        this.selectedDateString = dateString;
        loadSelectedDateMeals();
    }

    // ─── MealRecordAdapter.OnMealActionListener ───

    @Override
    public void onEditMeal(MealRecord record) {
        MealEditDialog dialog = new MealEditDialog(this, record.getDateString(), record, updated -> {
            loadMonthData();
            loadSelectedDateMeals();
        });
        dialog.show();
    }

    @Override
    public void onDeleteMeal(MealRecord record) {
        new MaterialAlertDialogBuilder(this)
                .setTitle("食事記録の削除")
                .setMessage("「" + record.getName() + "」を削除しますか？")
                .setPositiveButton("削除", (d, which) -> {
                    repository.deleteMealRecord(record.getId(), record.getDateString(), new MealRepository.OperationCallback() {
                        @Override
                        public void onSuccess() {
                            Toast.makeText(NutritionCalendarActivity.this, "食事記録を削除しました", Toast.LENGTH_SHORT).show();
                            loadMonthData();
                            loadSelectedDateMeals();
                        }

                        @Override
                        public void onError(Exception e) {
                            Toast.makeText(NutritionCalendarActivity.this, "削除に失敗しました: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                        }
                    });
                })
                .setNegativeButton("キャンセル", null)
                .show();
    }

    // ─── MealRepository.MealChangeListener ───

    @Override
    public void onMealsChanged(String affectedDate) {
        loadMonthData();
        if (affectedDate == null || affectedDate.equals(selectedDateString)) {
            loadSelectedDateMeals();
        }
    }
}
