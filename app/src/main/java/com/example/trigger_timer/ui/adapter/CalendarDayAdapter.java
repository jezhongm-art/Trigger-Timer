package com.example.trigger_timer.ui.adapter;

import android.graphics.Color;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.model.MealRecord;

import java.util.Calendar;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Adapter for the 7-column month calendar grid.
 */
public class CalendarDayAdapter extends RecyclerView.Adapter<CalendarDayAdapter.DayViewHolder> {

    public interface OnDayClickListener {
        void onDayClick(String dateString);
    }

    private final Calendar calendar = Calendar.getInstance();
    private int year;
    private int month; // 0-based: 0 = Jan, 8 = Sep
    private int daysInMonth;
    private int firstDayOfWeekOffset; // Sunday = 0, Monday = 1...
    private String selectedDate;
    private final String todayDate;
    private Set<String> datesWithMeals = new HashSet<>();
    private OnDayClickListener listener;

    public CalendarDayAdapter(int year, int month, String initialSelectedDate, OnDayClickListener listener) {
        this.todayDate = MealRecord.formatDateString(System.currentTimeMillis());
        this.selectedDate = initialSelectedDate != null ? initialSelectedDate : todayDate;
        this.listener = listener;
        setMonth(year, month);
    }

    public void setMonth(int year, int month) {
        this.year = year;
        this.month = month;

        calendar.set(Calendar.YEAR, year);
        calendar.set(Calendar.MONTH, month);
        calendar.set(Calendar.DAY_OF_MONTH, 1);

        this.daysInMonth = calendar.getActualMaximum(Calendar.DAY_OF_MONTH);
        // Calendar.SUNDAY = 1 -> offset 0
        this.firstDayOfWeekOffset = calendar.get(Calendar.DAY_OF_WEEK) - 1;
        notifyDataSetChanged();
    }

    public void setDatesWithMeals(Set<String> dates) {
        this.datesWithMeals = dates != null ? dates : new HashSet<>();
        notifyDataSetChanged();
    }

    public void setSelectedDate(String dateString) {
        this.selectedDate = dateString;
        notifyDataSetChanged();
    }

    public String getSelectedDate() {
        return selectedDate;
    }

    public int getYear() {
        return year;
    }

    public int getMonth() {
        return month;
    }

    @Override
    public int getItemCount() {
        return firstDayOfWeekOffset + daysInMonth;
    }

    @NonNull
    @Override
    public DayViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_calendar_day, parent, false);
        return new DayViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull DayViewHolder holder, int position) {
        if (position < firstDayOfWeekOffset) {
            // Padding before day 1
            holder.tvDayNumber.setText("");
            holder.viewMealIndicator.setVisibility(View.INVISIBLE);
            holder.layoutDayCell.setBackgroundColor(Color.TRANSPARENT);
            holder.itemView.setOnClickListener(null);
            holder.itemView.setClickable(false);
            return;
        }

        int dayNumber = position - firstDayOfWeekOffset + 1;
        String dateString = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, dayNumber);

        holder.tvDayNumber.setText(String.valueOf(dayNumber));
        holder.itemView.setClickable(true);

        boolean isSelected = dateString.equals(selectedDate);
        boolean isToday = dateString.equals(todayDate);
        boolean hasMeals = datesWithMeals.contains(dateString);

        // Meal indicator
        holder.viewMealIndicator.setVisibility(hasMeals ? View.VISIBLE : View.INVISIBLE);

        // Day of week color for day number
        int dayOfWeek = (position % 7);
        if (isSelected) {
            holder.layoutDayCell.setBackgroundResource(R.drawable.bg_card_rounded);
            holder.layoutDayCell.setBackgroundTintList(ContextCompat.getColorStateList(holder.itemView.getContext(), R.color.accent_primary));
            holder.tvDayNumber.setTextColor(Color.WHITE);
            holder.viewMealIndicator.setBackgroundTintList(ContextCompat.getColorStateList(holder.itemView.getContext(), R.color.white));
        } else {
            if (isToday) {
                holder.layoutDayCell.setBackgroundResource(R.drawable.bg_badge);
                holder.layoutDayCell.setBackgroundTintList(ContextCompat.getColorStateList(holder.itemView.getContext(), R.color.card_stroke));
            } else {
                holder.layoutDayCell.setBackgroundResource(R.drawable.bg_card_inner);
                holder.layoutDayCell.setBackgroundTintList(null);
            }

            if (dayOfWeek == 0) { // Sunday
                holder.tvDayNumber.setTextColor(ContextCompat.getColor(holder.itemView.getContext(), R.color.accent_red));
            } else if (dayOfWeek == 6) { // Saturday
                holder.tvDayNumber.setTextColor(ContextCompat.getColor(holder.itemView.getContext(), R.color.accent_cyan));
            } else {
                holder.tvDayNumber.setTextColor(ContextCompat.getColor(holder.itemView.getContext(), R.color.text_primary));
            }
            holder.viewMealIndicator.setBackgroundTintList(ContextCompat.getColorStateList(holder.itemView.getContext(), R.color.accent_cyan));
        }

        holder.itemView.setOnClickListener(v -> {
            setSelectedDate(dateString);
            if (listener != null) {
                listener.onDayClick(dateString);
            }
        });
    }

    static class DayViewHolder extends RecyclerView.ViewHolder {
        final LinearLayout layoutDayCell;
        final TextView tvDayNumber;
        final View viewMealIndicator;

        DayViewHolder(@NonNull View itemView) {
            super(itemView);
            layoutDayCell = itemView.findViewById(R.id.layoutDayCell);
            tvDayNumber = itemView.findViewById(R.id.tvDayNumber);
            viewMealIndicator = itemView.findViewById(R.id.viewMealIndicator);
        }
    }
}
