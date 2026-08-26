kpackage com.example.trigger_timer.ui.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.example.trigger_timer.R;
import com.example.trigger_timer.model.TrainingRecipe;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.List;

public class RecipeListAdapter extends RecyclerView.Adapter<RecipeListAdapter.RecipeViewHolder> {

    public interface OnRecipeActionListener {
        void onStartRecipe(TrainingRecipe recipe);
        void onMenuClick(TrainingRecipe recipe, View anchorView);
    }

    private final Context context;
    private final List<TrainingRecipe> recipes = new ArrayList<>();
    private final OnRecipeActionListener listener;

    public RecipeListAdapter(Context context, OnRecipeActionListener listener) {
        this.context = context;
        this.listener = listener;
    }

    public void setRecipes(List<TrainingRecipe> newRecipes) {
        recipes.clear();
        if (newRecipes != null) {
            recipes.addAll(newRecipes);
        }
        notifyDataSetChanged();
    }

    public List<TrainingRecipe> getRecipes() {
        return new ArrayList<>(recipes);
    }

    public boolean onItemMove(int fromPosition, int toPosition) {
        if (fromPosition < 0 || fromPosition >= recipes.size() ||
            toPosition < 0 || toPosition >= recipes.size()) {
            return false;
        }
        java.util.Collections.swap(recipes, fromPosition, toPosition);
        notifyItemMoved(fromPosition, toPosition);
        return true;
    }

    @NonNull
    @Override
    public RecipeViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.item_recipe_card, parent, false);
        return new RecipeViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull RecipeViewHolder holder, int position) {
        TrainingRecipe recipe = recipes.get(position);

        holder.tvRecipeName.setText(recipe.getName());
        if (recipe.getDescription() != null && !recipe.getDescription().isEmpty()) {
            holder.tvRecipeDesc.setVisibility(View.VISIBLE);
            holder.tvRecipeDesc.setText(recipe.getDescription());
        } else {
            holder.tvRecipeDesc.setVisibility(View.GONE);
        }

        holder.tvRecipeSummary.setText(recipe.getSummaryText());

        holder.btnStartRecipe.setOnClickListener(v -> {
            if (listener != null) {
                listener.onStartRecipe(recipe);
            }
        });

        holder.btnMenu.setOnClickListener(v -> {
            if (listener != null) {
                listener.onMenuClick(recipe, holder.btnMenu);
            }
        });

        holder.itemView.setOnClickListener(v -> {
            if (listener != null) {
                listener.onStartRecipe(recipe);
            }
        });
    }

    @Override
    public int getItemCount() {
        return recipes.size();
    }

    static class RecipeViewHolder extends RecyclerView.ViewHolder {
        final TextView tvRecipeName;
        final TextView tvRecipeDesc;
        final TextView tvRecipeSummary;
        final ImageView btnMenu;
        final MaterialButton btnStartRecipe;

        RecipeViewHolder(@NonNull View itemView) {
            super(itemView);
            tvRecipeName = itemView.findViewById(R.id.tvRecipeName);
            tvRecipeDesc = itemView.findViewById(R.id.tvRecipeDesc);
            tvRecipeSummary = itemView.findViewById(R.id.tvRecipeSummary);
            btnMenu = itemView.findViewById(R.id.btnMenu);
            btnStartRecipe = itemView.findViewById(R.id.btnStartRecipe);
        }
    }
}
