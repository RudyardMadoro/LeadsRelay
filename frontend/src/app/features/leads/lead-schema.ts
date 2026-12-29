import type { LeadServiceItem } from './lead.models';

export interface FieldDefinition {
  id: string;
  key: string;
  version: number;
  label: string;
  description: string;
  type: string;
  options: string[];
  defaultValue: any;
  required: boolean;
  displayOrder: number;
  archived: boolean;
  serviceIds: string[];
  stageIds: string[];
  min?: number | null;
  max?: number | null;
  maxLength?: number | null;
}

export interface StageDefinition {
  id: string;
  name: string;
  colour: string;
  category: string;
  qualificationRequired: boolean;
  requiredFieldIds: string[];
  allowedTransitions: string[];
  archived: boolean;
}

export interface PipelineDefinition {
  id: string;
  name: string;
  archived: boolean;
  version: number;
  reopenPolicy: string;
  lostReasons: string[];
  stages: StageDefinition[];
}

export interface LeadSchema {
  defaultPipelineId: string;
  fields: FieldDefinition[];
  pipelines: PipelineDefinition[];
  services: (LeadServiceItem & {defaultPipelineId: string | null})[];
}
