import { Component } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { fieldError } from '../leads/lead-fields.component';
import { FieldDefinition, LeadSchema } from '../leads/lead-schema';
import { CatalogueEditor, EditorFeedbackComponent, MultipleOptionsComponent } from './catalogue-editor';

@Component({
  selector: 'app-fields-settings',
  imports: [FormsModule, EditorFeedbackComponent, MultipleOptionsComponent],
  templateUrl: './fields-settings.component.html'
})
export class FieldsSettingsComponent extends CatalogueEditor<LeadSchema,FieldDefinition> {
  readonly types: Record<string,string> = {
    SHORT_TEXT:'Single-line text',LONG_TEXT:'Multiline text',NUMBER:'Number',DATE:'Date',BOOLEAN:'Yes or no',
    SINGLE_SELECT:'Single select',MULTI_SELECT:'Multiple select',EMAIL:'Email',PHONE:'Phone',DECIMAL:'Decimal',CURRENCY:'Currency'
  };
  readonly typeKeys = Object.keys(this.types);
  constructor() { super('settings/lead-schema'); }

  add() {
    this.edit({id:'',key:'',label:'',version:0,description:'',type:'SHORT_TEXT',required:false,
      archived:false,defaultValue:null,displayOrder:this.data()!.fields.length,serviceIds:[],stageIds:[],options:[]});
  }
  stages() {
    return this.data()!.pipelines.flatMap(p => p.stages.map(s => ({
      id:s.id,name:p.name+' · '+s.name,detail:s.archived || p.archived ? 'Archived' : ''
    })));
  }
  resetType(f: FieldDefinition) {
    f.options = [];
    f.defaultValue = null;
    f.min = f.max = f.maxLength = null;
  }
  numeric(f: FieldDefinition) { return ['NUMBER','DECIMAL','CURRENCY'].includes(f.type); }
  select(f: FieldDefinition) { return f.type.endsWith('_SELECT'); }
  text(f: FieldDefinition) { return ['SHORT_TEXT','LONG_TEXT','EMAIL','PHONE'].includes(f.type); }
  save(f: FieldDefinition) {
    const options = f.options.map(s => s.trim()).filter(Boolean);
    const payload = {...f,options};
    if (!/^[a-zA-Z][a-zA-Z0-9_-]{0,79}$/.test(f.key) || !f.label.trim()) {
      this.error.set('Enter a label and a valid stable key.'); return;
    }
    if (this.select(f) && (!options.length || new Set(options).size !== options.length)) {
      this.error.set('Provide one or more unique choices.'); return;
    }
    if (f.min != null && f.max != null && f.min > f.max) {
      this.error.set('Minimum cannot exceed maximum.'); return;
    }
    const validation = fieldError({...payload,required:false},f.defaultValue);
    if (validation) { this.error.set('Default value — ' + validation); return; }
    if (f.archived && !this.data()!.fields.find(item => item.id === f.id)?.archived &&
        !confirm('Archive this field? Existing values will remain on file.')) return;
    this.persist('settings/fields',{...payload,id:f.id || null},'Custom field saved.');
  }
}
