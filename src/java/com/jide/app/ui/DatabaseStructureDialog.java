package com.jide.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.LayoutInflater;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.FrameLayout;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import com.jide.app.R;
import com.jide.app.database.DatabaseEngine;
import com.jide.app.database.DatabaseTableStructure;
import java.util.ArrayList;
import java.util.List;

public final class DatabaseStructureDialog {
    public enum Section { COLUMNS, KEYS, INDEXES }
    public interface Callback { void complete(DatabaseTableStructure value, Throwable failure); }
    public static final class ApplyCancelled extends java.util.concurrent.CancellationException {}
    public interface Listener {
        void load(Callback callback);
        void apply(DatabaseTableStructure.Plan plan, Callback callback);
        void onDismiss();
    }
    private final Activity activity;
    private final boolean dark;
    private final Listener listener;
    private final AlertDialog dialog;
    private final View body;
    private final ProgressBar loading;
    private final ListView list;
    private final LinearLayout heading,columns;
    private final DatabaseResultScrollbars scrollbars;
    private final DatabaseResultScrollView horizontal;
    private final int[] sectionScrollX=new int[3];
    private final Paint[] fieldPaints=new Paint[3];
    private final int[] columnWidths=new int[3];
    private final ImageButton add, reload, revert, redo, remove, edit;
    private final TextView sqlPreview;
    private final TextView hint;
    private final TextView[] sectionTabs=new TextView[3];
    private final AnimatedTabBar sectionBar;
    private Section section=Section.COLUMNS;
    private String requestedObject;
    private final DatabaseStructureObjectEdits objectEdits=new DatabaseStructureObjectEdits();
    private DatabaseStructureObjectEdits.Draft selectedObject;
    private FieldDraft selected;
    private final List<FieldDraft> fields = new ArrayList<>();
    private final List<DraftState> undoHistory=new ArrayList<>(),redoHistory=new ArrayList<>();
    private static final int HISTORY_LIMIT=128;
    private DatabaseTableStructure snapshot;
    private boolean busy, closed, reloadRequired;
    private long requestGeneration;
    private AlertDialog child;
    private final List<AlertDialog> children=new ArrayList<>();
    private ThemePopupMenu actionMenu;
    private DatabaseTypePopup typePopup;
    private View menuAnchor;
    private float menuX,menuY;
    private boolean menuTouch;

    public DatabaseStructureDialog(Activity activity, boolean dark, String title, Listener listener) {
        this.activity=activity;this.dark=dark;this.listener=listener;
        View content=LayoutInflater.from(context()).inflate(R.layout.dialog_database_structure,null,false);
        body=content.findViewById(R.id.database_structure_body);
        loading=(ProgressBar)content.findViewById(R.id.database_structure_loading);
        setLoading(true);
        ((TextView)content.findViewById(R.id.database_structure_title)).setText(
                activity.getString(R.string.database_structure_edit_title,title));
        add=(ImageButton)content.findViewById(R.id.database_structure_add);
        edit=(ImageButton)content.findViewById(R.id.database_structure_edit);
        remove=(ImageButton)content.findViewById(R.id.database_structure_remove);
        reload=(ImageButton)content.findViewById(R.id.database_structure_reload);
        revert=(ImageButton)content.findViewById(R.id.database_structure_revert);
        redo=(ImageButton)content.findViewById(R.id.database_structure_redo);
        add.setOnClickListener(v->addCurrent());
        edit.setOnClickListener(v->editCurrent());
        remove.setOnClickListener(v->dropCurrent());
        reload.setOnClickListener(v->requestReload());
        revert.setOnClickListener(v->undo());
        redo.setOnClickListener(v->redo());
        list=(ListView)content.findViewById(R.id.database_structure_fields);
        list.setDivider(new ColorDrawable(color(R.color.database_table_border,R.color.database_table_border_dark)));
        list.setDividerHeight(dp(1));list.setAdapter(new FieldsAdapter());
        int height=Math.min(dp(190),(int)(activity.getResources().getDisplayMetrics().heightPixels*.25f));
        content.findViewById(R.id.database_structure_grid).getLayoutParams().height=height+dp(26);
        heading=(LinearLayout)content.findViewById(R.id.database_structure_heading);
        columns=(LinearLayout)content.findViewById(R.id.database_structure_grid_columns);
        hint=(TextView)content.findViewById(R.id.database_structure_hint);
        int[] tabs={R.id.database_structure_columns,R.id.database_structure_keys,R.id.database_structure_indexes};
        sectionBar=(AnimatedTabBar)content.findViewById(R.id.database_structure_tabs);
        for(int i=0;i<3;i++){
            final Section target=Section.values()[i];sectionTabs[i]=(TextView)content.findViewById(tabs[i]);
            sectionTabs[i].setOnClickListener(v->selectSection(target));
        }
        View sample=LayoutInflater.from(context()).inflate(R.layout.item_database_structure_field,list,false);
        int[] cellIds={R.id.database_structure_field_name,R.id.database_structure_field_type,R.id.database_structure_field_attributes};
        for(int i=0;i<3;i++)fieldPaints[i]=new Paint(((TextView)sample.findViewById(cellIds[i])).getPaint());
        scrollbars=(DatabaseResultScrollbars)content.findViewById(R.id.database_structure_scrollbars);
        scrollbars.setAlwaysVisible(true);scrollbars.setTheme(dark);
        scrollbars.setEdgeAligned(true);
        horizontal=(DatabaseResultScrollView)content.findViewById(R.id.database_structure_scroll);
        scrollbars.bind(horizontal,list);
        sqlPreview=(TextView)content.findViewById(R.id.database_structure_sql);
        theme(content);
        dialog=AppDialogs.builder(context()).setView(content)
                .setNegativeButton(R.string.database_cancel,null)
                .setPositiveButton(R.string.database_structure_apply,null).create();
        AppDialogs.prepareOriginalWidth(dialog,activity,dark,720);
        dialog.setOnShowListener(ignored->{
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->requestClose());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->preview());
            controls();load();
        });
        dialog.setOnCancelListener(ignored->requestClose());
        dialog.setOnKeyListener((d,key,event)->{
            if(key!=android.view.KeyEvent.KEYCODE_BACK)return false;
            if(event.getAction()==android.view.KeyEvent.ACTION_UP&&!busy)requestClose();
            return true;
        });
        dialog.setOnDismissListener(ignored->{if(closed)return;closed=true;scrollbars.close();dismissChildren();listener.onDismiss();});
    }
    public void show(){dialog.show();}
    /**
     * 可在加载前调用; 切换分区不会打开第二个字段编辑器。
     * May be called before loading; navigating never opens a second field editor.
     */
    public void selectSection(Section value){
        if(closed||value==null)return;
        if(section!=value){dismissChildren();changeSection(value);selected=null;selectedObject=null;requestedObject=null;}
        refresh();
    }
    private void changeSection(Section value){
        if(section==value)return;
        sectionScrollX[section.ordinal()]=horizontal.horizontalPosition();
        section=value;horizontal.restoreHorizontalPosition(sectionScrollX[value.ordinal()]);
    }
    public void selectObject(Section value,String name){
        if(closed||value==null)return;
        selectSection(value);requestedObject=name;
        if(snapshot!=null&&!busy){focusRequested();refresh();}
    }
    public void close(){closed=true;scrollbars.close();dismissChildren();dialog.dismiss();}
    private void dismissChildren(){if(typePopup!=null){typePopup.dismiss();typePopup=null;}if(actionMenu!=null){actionMenu.dismiss();actionMenu=null;}for(AlertDialog d:children)d.dismiss();children.clear();}
    private AlertDialog tracked(AlertDialog child){children.add(child);return child;}
    private void requestClose(){
        if(busy||closed)return;
        if(!dirty()){dialog.dismiss();return;}
        child=tracked(AppDialogs.builder(context()).setMessage(R.string.database_structure_discard_notice)
            .setNegativeButton(R.string.database_workspace_keep,null)
            .setPositiveButton(R.string.database_workspace_discard,(d,w)->dialog.dismiss()).show());
    }
    private void controls(){
        dialog.setCancelable(false);dialog.setCanceledOnTouchOutside(false);
        if(dialog.getButton(AlertDialog.BUTTON_POSITIVE)!=null){
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!busy&&dirty());
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(!busy);
        }
        add.setEnabled(!busy&&snapshot!=null);revert.setEnabled(!busy&&!undoHistory.isEmpty());
        redo.setEnabled(!busy&&!redoHistory.isEmpty());reload.setEnabled(!busy);
        list.setEnabled(!busy);
        edit.setEnabled(!busy&&canEditCurrent());
        remove.setEnabled(!busy&&canDropCurrent());
        for(TextView tab:sectionTabs)tab.setEnabled(!busy);
        for(View action:new View[]{add,edit,remove,revert,redo,reload})action.setAlpha(action.isEnabled()?1f:ToolbarTheme.DISABLED_ALPHA);
    }
    private void requestReload(){
        if(busy)return;
        if(reloadRequired){verifyStructure(false);return;}
        if(!dirty()){load();return;}
        child=tracked(AppDialogs.builder(context()).setMessage(R.string.database_structure_discard_notice)
            .setNegativeButton(R.string.database_workspace_keep,null)
            .setPositiveButton(R.string.database_structure_reload,(d,w)->load()).show());
    }
    private void load(){
        final long request=++requestGeneration;
        busy=true;setLoading(true);controls();
        listener.load((value,failure)->{
            if(closed||request!=requestGeneration)return;requestGeneration++;busy=false;
            setLoading(false);
            if(failure==null)install(value);else{controls();showExecutionError(failure);}
        });
    }
    private void setLoading(boolean value){
        body.setVisibility(value?View.INVISIBLE:View.VISIBLE);
        loading.setVisibility(value?View.VISIBLE:View.GONE);
    }
    private void install(DatabaseTableStructure value){
        undoHistory.clear();redoHistory.clear();
        snapshot=value;reloadRequired=false;selected=null;selectedObject=null;fields.clear();
        for(DatabaseTableStructure.Field field:value.fields)fields.add(new FieldDraft(field));
        objectEdits.install(value);focusRequested();
        refresh();
    }
    private static final class DraftState {
        final List<FieldDraft> fields=new ArrayList<>();
        List<DatabaseStructureObjectEdits.Draft> objects;
        Section section;int selectedField,selectedObject;
    }
    private DraftState draftState(){
        DraftState state=new DraftState();
        for(FieldDraft field:fields)state.fields.add(new FieldDraft(field));
        state.objects=objectEdits.copyDrafts();state.section=section;
        state.selectedField=fields.indexOf(selected);state.selectedObject=objectEdits.indexOf(selectedObject);
        return state;
    }
    private static boolean sameDraft(DraftState a,DraftState b){
        if(a.fields.size()!=b.fields.size()||a.objects.size()!=b.objects.size())return false;
        for(int i=0;i<a.fields.size();i++){
            FieldDraft x=a.fields.get(i),y=b.fields.get(i);
            if(x.original!=y.original||x.deleted!=y.deleted||!x.name.equals(y.name)
                    ||!x.type.equalsIgnoreCase(y.type)||!x.attributes.trim().equals(y.attributes.trim()))return false;
        }
        for(int i=0;i<a.objects.size();i++){
            DatabaseStructureObjectEdits.Draft x=a.objects.get(i),y=b.objects.get(i);
            if(x.original!=y.original||x.deleted!=y.deleted||!x.value.definition.equals(y.value.definition))return false;
        }
        return true;
    }
    private void remember(DraftState before){
        if(sameDraft(before,draftState()))return;
        undoHistory.add(before);if(undoHistory.size()>HISTORY_LIMIT)undoHistory.remove(0);
        redoHistory.clear();
    }
    private void restoreDraft(DraftState state){
        fields.clear();for(FieldDraft field:state.fields)fields.add(new FieldDraft(field));
        objectEdits.restoreDrafts(state.objects);changeSection(state.section);requestedObject=null;
        selected=state.selectedField<0||state.selectedField>=fields.size()?null:fields.get(state.selectedField);
        selectedObject=objectEdits.at(state.selectedObject);refresh();
    }
    private void undo(){moveHistory(undoHistory,redoHistory);}
    private void redo(){moveHistory(redoHistory,undoHistory);}
    private void moveHistory(List<DraftState> from,List<DraftState> to){
        if(closed||busy||snapshot==null||from.isEmpty())return;
        dismissChildren();to.add(draftState());
        if(to.size()>HISTORY_LIMIT)to.remove(0);
        restoreDraft(from.remove(from.size()-1));
    }
    private void stageField(FieldDraft draft,String name,String type,String attributes){
        DraftState before=draftState();FieldDraft target=draft==null?new FieldDraft():draft;
        target.name=name;target.type=type;target.attributes=attributes;target.deleted=false;target.revision++;
        if(draft==null)fields.add(target);selected=target;remember(before);refresh();
        if(draft==null)list.setSelection(fields.size()-1);
    }
    private void stageObject(DatabaseStructureObjectEdits.Draft draft,String definition,boolean keys){
        DraftState before=draftState();selectedObject=objectEdits.stage(draft,definition,keys);
        remember(before);refresh();
        if(draft==null)list.setSelection(objectEdits.rows(keys).size()-1);
    }
    private void toggleObjectDrop(DatabaseStructureObjectEdits.Draft draft){
        DraftState before=draftState();objectEdits.toggleDrop(draft);
        if(!objectEdits.contains(draft))selectedObject=null;remember(before);refresh();
    }
    private void revertObject(DatabaseStructureObjectEdits.Draft draft){
        DraftState before=draftState();objectEdits.revert(draft);
        if(!objectEdits.contains(draft))selectedObject=null;remember(before);refresh();
    }
    private void revertField(FieldDraft field){
        DraftState before=draftState();field.name=field.original.name;field.type=field.original.type;
        field.attributes=field.original.attributes;field.deleted=false;field.revision++;remember(before);refresh();
    }
    private boolean dirty(){for(FieldDraft f:fields)if(f.changed())return true;return objectEdits.dirty();}
    private DatabaseTableStructure.Plan plan(){
        List<DatabaseTableStructure.Change> changes=new ArrayList<>();
        for(FieldDraft f:fields){
            if(f.original==null)changes.add(DatabaseTableStructure.Change.add(f.name,f.type,f.attributes));
            else if(f.deleted)changes.add(DatabaseTableStructure.Change.drop(f.original.name));
            else if(f.changed())changes.add(DatabaseTableStructure.Change.modify(f.original.name,f.name,f.type,f.attributes));
        }
        return snapshot.plan(changes,objectEdits.changes());
    }
    private void preview(){
        if(busy||closed||!dirty())return;
        if(reloadRequired){verifyStructure(true);return;}
        final DatabaseTableStructure.Plan plan;
        try{plan=plan();}catch(IllegalArgumentException invalid){showExecutionError(invalid);return;}
        child=tracked(DatabaseSqlPreviewDialog.show(activity,dark,
            activity.getString(R.string.database_structure_preview),plan.sql,
            activity.getString(R.string.database_structure_execute_notice),
            activity.getString(R.string.database_structure_execute),()->execute(plan)));
    }
    private void verifyStructure(boolean previewAfter){
        if(closed||busy||snapshot==null)return;
        final DatabaseTableStructure opened=snapshot;final long request=++requestGeneration;
        busy=true;setLoading(true);controls();
        listener.load((value,failure)->{
            if(closed||request!=requestGeneration)return;requestGeneration++;busy=false;setLoading(false);
            if(failure!=null){controls();showExecutionError(failure);return;}
            if(opened.sameSchema(value)){
                reloadRequired=false;refresh();
                if(previewAfter&&dirty())preview();
                return;
            }
            reloadRequired=true;controls();
            if(activity.isFinishing()||activity.isDestroyed())return;
            child=tracked(AppDialogs.builder(context()).setTitle(R.string.database_structure_conflict)
                .setMessage(R.string.database_structure_conflict_notice)
                .setNegativeButton(R.string.database_workspace_keep,null)
                .setPositiveButton(R.string.database_structure_reload,(d,w)->{
                    if(!closed&&!busy&&snapshot==opened)install(value);
                }).show());
        });
    }
    private boolean previewCurrent(DatabaseTableStructure.Plan reviewed){
        if(busy||closed||reloadRequired||snapshot!=reviewed.snapshot||!dirty())return false;
        try{return reviewed.sql.equals(plan().sql);}catch(IllegalArgumentException invalid){return false;}
    }
    private void execute(DatabaseTableStructure.Plan plan){
        if(!previewCurrent(plan))return;busy=true;controls();
        final long request=++requestGeneration;
        listener.apply(plan,(value,failure)->{
            if(closed||request!=requestGeneration)return;requestGeneration++;busy=false;
            if(failure instanceof DatabaseStructureDialog.ApplyCancelled){controls();return;}
            if(failure==null)install(value);
            else{reloadRequired=DatabaseEngine.structureRequiresRecheck(failure);controls();showExecutionError(failure);}
        });
    }
    private void showExecutionError(Throwable failure){
        if(closed||activity.isFinishing()||activity.isDestroyed())return;
        AlertDialog problem=tracked(AppDialogs.builder(context()).setTitle(R.string.database_structure_failed)
            .setMessage(error(failure)+"\n\n"+activity.getString(reloadRequired
                ?R.string.database_structure_verify_notice:R.string.database_structure_retry_notice))
            .setPositiveButton(android.R.string.ok,null).show());
        TextView message=(TextView)problem.findViewById(android.R.id.message);
        if(message!=null)message.setTextIsSelectable(true);
    }
    private boolean canEditCurrent(){return section==Section.COLUMNS?selected!=null&&fields.contains(selected)&&!selected.deleted:
            selectedObject!=null&&objectEdits.rows(section==Section.KEYS).contains(selectedObject)&&!selectedObject.deleted&&selectedObject.editable();}
    private boolean canDropCurrent(){return section==Section.COLUMNS?selected!=null&&fields.contains(selected):
            selectedObject!=null&&objectEdits.rows(section==Section.KEYS).contains(selectedObject)&&selectedObject.editable();}
    private void addCurrent(){
        if(closed||busy||snapshot==null)return;
        if(section==Section.COLUMNS){edit(null);return;}
        final DatabaseTableStructure opened=snapshot;final Section openedSection=section;
        String column=fields.isEmpty()?"column":fields.get(0).name;
        String quoted="`"+column.replace("`","``")+"`";
        if(section==Section.KEYS)new ThemePopupMenu(activity,dark).widthDp(180)
            .add(R.string.database_structure_primary_key,()->{if(objectEditorCurrent(opened,openedSection,null,null))editObject(null,"PRIMARY KEY ("+quoted+")");})
            .add(R.string.database_structure_foreign_key,()->{if(objectEditorCurrent(opened,openedSection,null,null))editObject(null,"CONSTRAINT `fk_name` FOREIGN KEY ("+quoted+") REFERENCES `referenced_table` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT");})
            .show(add,true);
        else editObject(null,"INDEX `idx_name` ("+quoted+")");
    }
    private void editCurrent(){
        if(!canEditCurrent())return;
        if(section==Section.COLUMNS)edit(selected);else editObject(selectedObject,selectedObject.value.definition);
    }
    private void dropCurrent(){
        if(closed||busy||!canDropCurrent())return;
        if(section==Section.COLUMNS){toggleDrop(selected);return;}
        toggleObjectDrop(selectedObject);
    }
    private void focusRequested(){
        if(requestedObject==null)return;
        int position=-1;
        if(section==Section.COLUMNS){for(int i=0;i<fields.size();i++){
            FieldDraft field=fields.get(i);if(field.name.equals(requestedObject)||field.original!=null&&field.original.name.equals(requestedObject)){selected=field;position=i;break;}
        }}else{selectedObject=objectEdits.find(section==Section.KEYS,requestedObject);position=objectEdits.rows(section==Section.KEYS).indexOf(selectedObject);}
        requestedObject=null;if(position>=0)list.setSelectionFromTop(position,0);
    }
    private boolean objectEditorCurrent(DatabaseTableStructure opened,Section openedSection,DatabaseStructureObjectEdits.Draft draft,DatabaseTableStructure.SchemaObject openedValue){
        return !closed&&!busy&&snapshot==opened&&section==openedSection&&section!=Section.COLUMNS
                &&(draft==null||selectedObject==draft&&objectEdits.rows(section==Section.KEYS).contains(draft)&&draft.value==openedValue&&!draft.deleted&&draft.editable());
    }
    private void editObject(DatabaseStructureObjectEdits.Draft draft,String initial){
        final DatabaseTableStructure opened=snapshot;final Section openedSection=section;
        final DatabaseTableStructure.SchemaObject openedValue=draft==null?null:draft.value;
        if(snapshot==null||!objectEditorCurrent(opened,openedSection,draft,openedValue))return;
        LinearLayout box=new LinearLayout(context());box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(12),dp(8),dp(12),dp(8));
        box.addView(text(activity.getString(R.string.database_structure_object_definition_hint),12));
        EditText definition=new EditText(context());definition.setSaveEnabled(false);definition.setSingleLine(false);definition.setMinLines(3);definition.setMaxLines(8);
        definition.setGravity(Gravity.TOP|Gravity.START);definition.setTypeface(Typeface.MONOSPACE);definition.setTextSize(12);definition.setText(initial);
        definition.setPadding(dp(8),dp(4),dp(8),dp(4));
        definition.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(65536)});
        LinearLayout.LayoutParams definitionParams=new LinearLayout.LayoutParams(-1,-2);definitionParams.topMargin=dp(4);
        box.addView(definition,definitionParams);TextView problem=text("",12);box.addView(problem);
        ScrollView scroll=new ScrollView(context());scroll.addView(box);
        AlertDialog form=tracked(AppDialogs.builder(context()).setTitle(draft==null?R.string.database_structure_object_add:R.string.database_structure_object_edit)
            .setView(scroll).setNegativeButton(R.string.database_cancel,null).setPositiveButton(draft==null?android.R.string.ok:R.string.database_structure_save,null).create());
        form.setOnShowListener(ignored->form.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!objectEditorCurrent(opened,openedSection,draft,openedValue)){form.dismiss();return;}
            try{stageObject(draft,definition.getText().toString().trim(),openedSection==Section.KEYS);form.dismiss();}
            catch(IllegalArgumentException invalid){problem.setText(error(invalid));}
        }));form.show();
    }
    private void objectMenu(View anchor,DatabaseStructureObjectEdits.Draft draft){
        if(closed||busy||!objectEdits.rows(section==Section.KEYS).contains(draft))return;
        final DatabaseTableStructure opened=snapshot;final Section openedSection=section;
        final DatabaseTableStructure.SchemaObject openedValue=draft.value;
        ThemePopupMenu menu=new ThemePopupMenu(activity,dark).widthDp(210)
            .add(R.string.database_structure_object_view,()->{if(closed||busy||snapshot!=opened||section!=openedSection||!objectEdits.contains(draft))return;
                tracked(DatabaseSqlPreviewDialog.show(activity,dark,draft.value.name,draft.value.definition,
                    draft.editable()?"":activity.getString(R.string.database_structure_object_read_only,draft.value.readOnlyReason),
                    activity.getString(android.R.string.ok),()->{}));})
            .add(R.string.database_structure_object_edit,()->{if(objectEditorCurrent(opened,openedSection,draft,openedValue))editObject(draft,draft.value.definition);},!draft.deleted&&draft.editable())
            .add(draft.deleted?R.string.database_structure_object_restore:R.string.database_structure_object_drop,()->{
                if(closed||busy||snapshot!=opened||section!=openedSection||selectedObject!=draft||draft.value!=openedValue||!objectEdits.contains(draft))return;toggleObjectDrop(draft);
            },draft.editable())
            .add(R.string.database_structure_revert,()->{if(closed||busy||snapshot!=opened||section!=openedSection||selectedObject!=draft||draft.value!=openedValue||!objectEdits.contains(draft))return;revertObject(draft);},draft.changed());
        showActionMenu(menu,anchor);
    }
    private void edit(FieldDraft draft){
        if(snapshot==null||!fieldEditorCurrent(snapshot,draft))return;
        final DatabaseTableStructure formSnapshot=snapshot;
        final int formRevision=draft==null?0:draft.revision;
        LinearLayout box=new LinearLayout(context());box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(12),dp(4),dp(12),dp(4));
        EditText name=input(box,R.string.database_structure_name,draft==null?"":draft.name);
        EditText type=input(box,R.string.database_structure_type,draft==null?"varchar(255)":draft.type);
        typeDropdown(type,formSnapshot,draft);
        DatabaseColumnAttributeForm attributes=new DatabaseColumnAttributeForm(activity,dark,box,formSnapshot,draft==null?" NULL":draft.attributes);
        TextView error=attributes.problem;
        ScrollView scroll=new ScrollView(context());scroll.addView(box);
        AlertDialog.Builder builder=AppDialogs.builder(context()).setTitle(draft==null?R.string.database_structure_add:R.string.database_structure_edit_field)
            .setView(scroll).setNegativeButton(R.string.database_cancel,null).setPositiveButton(draft==null?android.R.string.ok:R.string.database_structure_save,null);
        if(draft!=null)builder.setNeutralButton(R.string.database_structure_drop_field,null);
        child=tracked(builder.create());
        final AlertDialog form=child;
        form.setOnShowListener(ignored->{
            if(draft!=null)form.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
                if(fieldEditorCurrent(formSnapshot,draft)&&draft.revision==formRevision)toggleDrop(draft);
                form.dismiss();
            });
            form.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!fieldEditorCurrent(formSnapshot,draft)||draft!=null&&draft.revision!=formRevision){form.dismiss();return;}
            String n=name.getText().toString().trim(),t=type.getText().toString().trim(),suffix;
            try{
                suffix=attributes.value();
                List<DatabaseTableStructure.Change> check=new ArrayList<>();
                check.add(draft==null||draft.original==null?DatabaseTableStructure.Change.add(n,t,suffix)
                    :DatabaseTableStructure.Change.modify(draft.original.name,n,t,suffix));
                // 在此校验类型/标识符; 多字段的最终冲突留到 Preview 检查。
                // Validate type/identifier now; final multi-field conflicts are checked in Preview.
                if(draft==null||draft.original==null||!n.equals(draft.original.name)||!t.equalsIgnoreCase(draft.original.type)
                        ||!suffix.trim().equals(draft.original.attributes.trim()))snapshot.plan(check);
            }catch(IllegalArgumentException invalid){error.setText(error(invalid));return;}
            stageField(draft,n,t,suffix);form.dismiss();
        });});form.show();
    }
    private void fieldMenu(View anchor,FieldDraft field){
        if(closed||busy||section!=Section.COLUMNS||!fields.contains(field))return;
        final DatabaseTableStructure opened=snapshot;
        ThemePopupMenu menu=new ThemePopupMenu(activity,dark).widthDp(210);
        menu.add(R.string.database_structure_edit_field,()->edit(field),!field.deleted);
        menu.add(field.deleted?R.string.database_structure_restore_field:R.string.database_structure_drop_field,()->toggleDrop(field));
        if(field.original!=null&&field.changed())menu.add(R.string.database_structure_revert,()->{
            if(closed||busy||snapshot!=opened||section!=Section.COLUMNS||!fields.contains(field))return;
            revertField(field);
        });showActionMenu(menu,anchor);
    }
    /**
     * 保留原生文本选中区域，尾部只放一个紧凑的候选按钮。
     * Keep the native text selection area, with a compact trailing candidate button.
     */
    private void typeDropdown(EditText input,DatabaseTableStructure opened,FieldDraft field){
        LinearLayout line=(LinearLayout)input.getParent();
        LinearLayout.LayoutParams original=(LinearLayout.LayoutParams)input.getLayoutParams();
        int position=line.indexOfChild(input);line.removeView(input);
        FrameLayout frame=new FrameLayout(context());line.addView(frame,position,original);
        input.setPadding(dp(8),dp(4),dp(36),dp(4));
        frame.addView(input,new FrameLayout.LayoutParams(-1,-2));
        ImageButton arrow=new ImageButton(context());arrow.setImageResource(R.drawable.ic_chevron_down);
        arrow.setColorFilter(color(R.color.icon_light,R.color.icon_dark));
        arrow.setContentDescription(activity.getString(R.string.database_structure_common_types));
        arrow.setPadding(dp(10),dp(10),dp(10),dp(10));IconButtonStyle.apply(arrow,dark);
        frame.addView(arrow,new FrameLayout.LayoutParams(dp(32),dp(32),Gravity.END|Gravity.CENTER_VERTICAL));
        arrow.setOnClickListener(v->{
            if(!fieldEditorCurrent(opened,field))return;
            int[] labels={R.string.database_structure_type_int,R.string.database_structure_type_bigint,R.string.database_structure_type_varchar,
                R.string.database_structure_type_text,R.string.database_structure_type_decimal,R.string.database_structure_type_datetime,
                R.string.database_structure_type_timestamp,R.string.database_structure_type_date,R.string.database_structure_type_boolean,
                R.string.database_structure_type_double,R.string.database_structure_type_blob};
            String[] types={"int","bigint","varchar(255)","text","decimal(10,2)","datetime","timestamp","date","tinyint(1)","double","blob"};
            if(typePopup!=null&&typePopup.isShowing()){typePopup.dismiss();return;}
            DatabaseTypePopup candidates=new DatabaseTypePopup(activity,dark,labels,types,input.getText().toString(),value->{
                if(fieldEditorCurrent(opened,field)){input.setText(value);input.setSelection(input.length());}
            });
            candidates.setOnDismissListener(()->{
                if(typePopup==candidates)typePopup=null;
                arrow.animate().rotation(0f).setDuration(160).start();
            });
            if(actionMenu!=null)actionMenu.dismiss();typePopup=candidates;
            arrow.animate().rotation(180f).setDuration(160).start();candidates.show(frame);
        });
    }
    /**
     * 在按下面时记录位置，正常滚动仍交给 ListView 处理。
     * Capture the down point while allowing the ListView to own normal scrolling.
     */
    private void bindMenuPoint(View row){
        row.setOnTouchListener((view,event)->{
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){menuAnchor=view;menuX=event.getRawX();menuY=event.getRawY();menuTouch=true;}
            else if(action==MotionEvent.ACTION_CANCEL)menuTouch=false;
            return false;
        });
    }
    private void showActionMenu(ThemePopupMenu menu,View anchor){
        if(actionMenu!=null)actionMenu.dismiss();actionMenu=menu;
        PopupWindow window=menu.createWindow(true);View content=window.getContentView();
        content.measure(View.MeasureSpec.makeMeasureSpec(window.getWidth(),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        Rect bounds=new Rect();anchor.getWindowVisibleDisplayFrame(bounds);
        int[] location=new int[2];anchor.getLocationOnScreen(location);
        int x=menuTouch&&menuAnchor==anchor?Math.round(menuX):location[0]+Math.min(anchor.getWidth()/2,dp(80));
        int y=menuTouch&&menuAnchor==anchor?Math.round(menuY):location[1]+anchor.getHeight()/2;
        int margin=dp(8),width=window.getWidth(),height=content.getMeasuredHeight();
        x=Math.max(bounds.left+margin,Math.min(x,bounds.right-margin-width));
        y=Math.max(bounds.top+margin,Math.min(y,bounds.bottom-margin-height));
        // 对话框有自己的装饰坐标原点。原始触点坐标是屏幕绝对
        // Dialogs have their own decor origin. Raw touch positions are absolute screen
        // 坐标，而吸附的 PopupWindow 位置默认按该装饰原点计算。
        // coordinates, while attached PopupWindow positions otherwise use that decor.
        if(Build.VERSION.SDK_INT>=23)window.setIsLaidOutInScreen(true);
        else{
            int[] screen=new int[2],inWindow=new int[2];
            anchor.getLocationOnScreen(screen);anchor.getLocationInWindow(inWindow);
            x-=screen[0]-inWindow[0];y-=screen[1]-inWindow[1];
        }
        menuTouch=false;window.showAtLocation(anchor,Gravity.TOP|Gravity.LEFT,x,y);
    }
    private void toggleDrop(FieldDraft field){
        if(closed||busy||snapshot==null||section!=Section.COLUMNS||!fields.contains(field))return;
        DraftState before=draftState();
        if(field.original==null){fields.remove(field);if(selected==field)selected=null;}
        else{field.deleted=!field.deleted;field.revision++;}
        remember(before);refresh();
    }
    private boolean fieldEditorCurrent(DatabaseTableStructure opened,FieldDraft field){
        return !closed&&!busy&&snapshot==opened&&section==Section.COLUMNS&&(field==null||fields.contains(field)&&!field.deleted);
    }
    private void refresh(){
        refreshSections();
        updateColumnWidths();
        ((BaseAdapter)list.getAdapter()).notifyDataSetChanged();controls();
        scrollbars.contentChanged();
        if(snapshot==null||!dirty())sqlPreview.setText(R.string.database_structure_sql_empty);
        else try{sqlPreview.setText(plan().sql);}catch(IllegalArgumentException invalid){sqlPreview.setText(error(invalid));}
        remove.setContentDescription(activity.getString(section==Section.COLUMNS?(selected!=null&&selected.deleted
                ?R.string.database_structure_restore_field:R.string.database_structure_drop_field):selectedObject!=null&&selectedObject.deleted
                ?R.string.database_structure_object_restore:R.string.database_structure_object_drop));
    }
    private void refreshSections(){
        int columnCount=0;for(FieldDraft field:fields)if(!field.deleted)columnCount++;
        int[] counts={columnCount,objectEdits.count(true),objectEdits.count(false)};
        int[] labels={R.string.database_structure_columns_count,R.string.database_structure_keys_count,R.string.database_structure_indexes_count};
        for(int i=0;i<3;i++){
            sectionTabs[i].setText(activity.getString(labels[i],counts[i]));
            sectionTabs[i].setTextColor(color(i==section.ordinal()?R.color.database_table_cell_focus:R.color.database_table_text,i==section.ordinal()?R.color.database_table_cell_focus_dark:R.color.database_table_text_dark));
            sectionTabs[i].setSelected(i==section.ordinal());
        }
        sectionBar.setSelection(section.ordinal(),color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark),
                color(R.color.database_table_border,R.color.database_table_border_dark));
        int[] titles=section==Section.COLUMNS?new int[]{R.string.database_structure_name,R.string.database_structure_type,R.string.database_structure_attributes}:
                new int[]{R.string.database_structure_object_name,R.string.database_structure_object_kind,R.string.database_structure_object_definition};
        for(int i=0;i<3;i++)((TextView)heading.getChildAt(i)).setText(titles[i]);
        hint.setText(section==Section.COLUMNS?R.string.database_structure_edit_hint:R.string.database_structure_object_hint);
        add.setContentDescription(activity.getString(section==Section.COLUMNS?R.string.database_structure_add:R.string.database_structure_object_add));
        edit.setContentDescription(activity.getString(section==Section.COLUMNS?R.string.database_structure_edit_field:R.string.database_structure_object_edit));
    }
    private final class FieldsAdapter extends BaseAdapter {
        public int getCount(){return section==Section.COLUMNS?fields.size():objectEdits.rows(section==Section.KEYS).size();}
        public Object getItem(int p){return section==Section.COLUMNS?fields.get(p):objectEdits.rows(section==Section.KEYS).get(p);}public long getItemId(int p){return p;}
        public View getView(int p,View recycled,ViewGroup parent){
            if(section!=Section.COLUMNS)return objectRow(p,recycled,parent);
            FieldDraft field=fields.get(p);
            View row=recycled==null?LayoutInflater.from(context()).inflate(R.layout.item_database_structure_field,parent,false):recycled;
            TextView name=(TextView)row.findViewById(R.id.database_structure_field_name);
            TextView type=(TextView)row.findViewById(R.id.database_structure_field_type);
            TextView attributes=(TextView)row.findViewById(R.id.database_structure_field_attributes);
            name.setText(fieldName(field));
            type.setText(field.type);
            attributes.setText(fieldAttributes(field));
            TextView[] cells={name,type,attributes};
            applyColumnWidths(cells);
            int foreground=color(R.color.database_table_text,R.color.database_table_text_dark);
            name.setTextColor(foreground);type.setTextColor(foreground);
            attributes.setTextColor(color(R.color.database_table_muted,R.color.database_table_muted_dark));
            name.setPaintFlags(field.deleted?name.getPaintFlags()|Paint.STRIKE_THRU_TEXT_FLAG:name.getPaintFlags()&~Paint.STRIKE_THRU_TEXT_FLAG);
            row.setAlpha(field.deleted?.55f:1f);
            row.setBackgroundColor(rowBackground(field.changed(),field==selected));
            bindFieldActions(row,field);
            return row;
        }
    }
    private void bindFieldActions(View row,FieldDraft field){
        final DatabaseTableStructure opened=snapshot;
        bindMenuPoint(row);
        java.util.function.Consumer<Boolean> show=menu->{
            if(closed||busy||snapshot!=opened||section!=Section.COLUMNS||!fields.contains(field))return;
            selected=field;refresh();
            if(!menu&&field.original==null&&!field.deleted)edit(field);else fieldMenu(row,field);
        };
        row.setOnClickListener(v->show.accept(false));
        row.setOnLongClickListener(v->{show.accept(true);return true;});
    }
    private View objectRow(int p,View recycled,ViewGroup parent){
        DatabaseStructureObjectEdits.Draft draft=objectEdits.rows(section==Section.KEYS).get(p);
        View row=recycled==null?LayoutInflater.from(context()).inflate(R.layout.item_database_structure_field,parent,false):recycled;
        TextView name=(TextView)row.findViewById(R.id.database_structure_field_name),type=(TextView)row.findViewById(R.id.database_structure_field_type),definition=(TextView)row.findViewById(R.id.database_structure_field_attributes);
        name.setText(draft.label());type.setText(draft.value.kind.toString());definition.setText(draft.value.definition);
        TextView[] cells={name,type,definition};applyColumnWidths(cells);
        for(TextView cell:cells)cell.setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));
        name.setPaintFlags(draft.deleted?name.getPaintFlags()|Paint.STRIKE_THRU_TEXT_FLAG:name.getPaintFlags()&~Paint.STRIKE_THRU_TEXT_FLAG);
        row.setAlpha(draft.deleted?.55f:1f);row.setBackgroundColor(rowBackground(draft.changed(),draft==selectedObject));
        bindObjectActions(row,draft);return row;
    }
    private void bindObjectActions(View row,DatabaseStructureObjectEdits.Draft draft){
        bindMenuPoint(row);
        final DatabaseTableStructure opened=snapshot;final Section openedSection=section;
        java.util.function.Consumer<Boolean> show=menu->{
            if(closed||busy||snapshot!=opened||section!=openedSection||section==Section.COLUMNS
                    ||!objectEdits.rows(section==Section.KEYS).contains(draft))return;
            selectedObject=draft;refresh();
            if(!menu&&draft.original==null&&!draft.deleted&&draft.editable())editObject(draft,draft.value.definition);else objectMenu(row,draft);
        };
        row.setOnClickListener(v->show.accept(false));
        row.setOnLongClickListener(v->{show.accept(true);return true;});
    }
    private int rowBackground(boolean changed,boolean selected){
        if(changed)return color(R.color.database_table_modified,R.color.database_table_modified_dark);
        return color(selected?R.color.database_table_selected:R.color.database_table_surface,
                selected?R.color.database_table_selected_dark:R.color.database_table_surface_dark);
    }
    private String fieldName(FieldDraft field){return (field.deleted?"− ":"")+field.name;}
    private String fieldAttributes(FieldDraft field){return field.attributes.trim();}
    private void updateColumnWidths(){
        float[] measured=new float[3];
        for(int i=0;i<3;i++){TextView title=(TextView)heading.getChildAt(i);measured[i]=title.getPaint().measureText(title.getText().toString());}
        int count=section==Section.COLUMNS?fields.size():objectEdits.rows(section==Section.KEYS).size();
        for(int row=0;row<count;row++){
            String[] values;
            if(section==Section.COLUMNS){FieldDraft field=fields.get(row);values=new String[]{fieldName(field),field.type,fieldAttributes(field)};}
            else{DatabaseStructureObjectEdits.Draft draft=objectEdits.rows(section==Section.KEYS).get(row);values=new String[]{draft.label(),draft.value.kind.toString(),draft.value.definition};}
            for(int i=0;i<3;i++)measured[i]=Math.max(measured[i],fieldPaints[i].measureText(values[i]));
        }
        int total=0;
        for(int i=0;i<3;i++){
            columnWidths[i]=columnWidth(measured[i],dp(16),dp(64),dp(640));
            total+=columnWidths[i];
        }
        applyColumnWidths(heading.getChildAt(0),heading.getChildAt(1),heading.getChildAt(2));
        setColumnWidth(columns,total);
    }
    private void applyColumnWidths(View... cells){
        for(int i=0;i<cells.length;i++)setColumnWidth(cells[i],columnWidths[i]);
    }
    private void setColumnWidth(View cell,int width){
        ViewGroup.LayoutParams params=cell.getLayoutParams();
        if(params.width!=width){params.width=width;cell.setLayoutParams(params);}
    }
    static int columnWidth(float measured,int padding,int minimum,int maximum){
        return Math.max(minimum,(int)Math.min(maximum,Math.ceil(Math.max(0,measured))+padding));
    }
    private void theme(View content){
        content.setBackgroundColor(color(R.color.database_table_surface,R.color.database_table_surface_dark));
        colorTexts(content);
        content.findViewById(R.id.database_structure_heading).setBackgroundColor(color(R.color.database_table_header,R.color.database_table_header_dark));
        content.findViewById(R.id.database_structure_preview_scroll).setBackgroundColor(color(R.color.database_table_number,R.color.database_table_number_dark));
        sectionBar.setSelection(section.ordinal(),color(R.color.database_table_cell_focus,R.color.database_table_cell_focus_dark),
                color(R.color.database_table_border,R.color.database_table_border_dark));
        IconButtonStyle.applyTree(content,dark);
    }
    private void colorTexts(View view){
        if(view instanceof TextView)((TextView)view).setTextColor(color(R.color.database_table_text,R.color.database_table_text_dark));
        if(view instanceof ImageView&&((ImageView)view).getDrawable()!=null)((ImageView)view).getDrawable().setTint(color(R.color.icon_light,R.color.icon_dark));
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++)colorTexts(group.getChildAt(i));}
    }
    private int color(int light,int night){return activity.getResources().getColor(dark?night:light);}
    private static final class FieldDraft {
        DatabaseTableStructure.Field original;
        String name="",type="",attributes=" NULL";boolean deleted;int revision;
        FieldDraft(){}FieldDraft(DatabaseTableStructure.Field field){original=field;name=field.name;type=field.type;attributes=field.attributes;}
        FieldDraft(FieldDraft field){original=field.original;name=field.name;type=field.type;attributes=field.attributes;deleted=field.deleted;revision=field.revision;}
        boolean changed(){return original==null||deleted||!name.equals(original.name)||!type.equalsIgnoreCase(original.type)
                ||!attributes.trim().equals(original.attributes.trim());}
    }
    private EditText input(LinearLayout box,int label,String value){
        LinearLayout line=new LinearLayout(context());line.setGravity(Gravity.CENTER_VERTICAL);line.setMinimumHeight(dp(36));
        TextView title=text(activity.getString(label),12);title.setMinHeight(dp(32));line.addView(title,new LinearLayout.LayoutParams(dp(70),-2));
        EditText input=new EditText(context());input.setSingleLine(true);input.setSaveEnabled(false);input.setText(value);input.setTextSize(12);
        input.setIncludeFontPadding(true);input.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);input.setPadding(dp(8),dp(4),dp(8),dp(4));input.setMinHeight(dp(34));input.setMinimumHeight(dp(34));
        line.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=box.getChildCount()==0?0:dp(8);
        box.addView(line,params);return input;
    }
    private TextView text(String value,int size){TextView t=new TextView(context());t.setText(value);t.setTextSize(size);t.setGravity(Gravity.CENTER_VERTICAL);return t;}
    private Context context(){return AppDialogs.context(activity,dark);}
    private int dp(int n){return (int)(n*activity.getResources().getDisplayMetrics().density+.5f);}
    private static String error(Throwable t){return t.getMessage()==null?t.getClass().getSimpleName():t.getMessage();}
}
