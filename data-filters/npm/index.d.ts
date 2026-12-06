/*
 * Lumeer: Modern Data Definition and Processing Platform
 *
 * Copyright (C) since 2017 Lumeer.io, s.r.o. and/or its affiliates.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

/*
 * Declarations of the filter functions of @lumeer/data-filters 0.8.6. The arguments are structural, so the models of
 * web-ui and of 0.8.6 (constraints created by createConstraint or plain {type, config}) fit; the results are the same
 * document and link instance objects that were passed in.
 */

export interface FilterDocument {
  id?: string;
  collectionId?: string;
  data?: Record<string, any>;
  metaData?: {parentId?: string};
}

export interface FilterLinkInstance {
  id?: string;
  linkTypeId?: string;
  documentIds?: string[];
  data?: Record<string, any>;
}

export interface FilterConstraint {
  type?: string;
  config?: any;
}

export interface FilterAttribute {
  id?: string;
  constraint?: FilterConstraint;
  lock?: any;
}

export interface FilterCollection {
  id?: string;
  attributes?: FilterAttribute[];
}

export interface FilterLinkType {
  id?: string;
  collectionIds?: string[];
  attributes?: FilterAttribute[];
}

export interface FilterConditionValue {
  type?: string;
  value?: any;
}

export interface FilterQueryStem {
  collectionId?: string;
  linkTypeIds?: string[];
  documentIds?: string[];
  filters?: {collectionId?: string; attributeId?: string; condition?: string; conditionValues?: FilterConditionValue[]}[];
  linkFilters?: {linkTypeId?: string; attributeId?: string; condition?: string; conditionValues?: FilterConditionValue[]}[];
}

export interface FilterQuery {
  stems?: FilterQueryStem[];
  fulltexts?: string[];
  page?: number;
  pageSize?: number;
}

/** ConstraintData of 0.8.6 (users, teams, currentUser, durationUnitsMap, currencyData, selectionLists, views, timezone, locale) */
export interface FilterConstraintData {
  users?: {id?: string; name?: string; email?: string}[];
  teams?: {id?: string; name?: string; users?: string[]}[];
  currentUser?: {id?: string; name?: string; email?: string};
  durationUnitsMap?: Record<string, string>;
  currencyData?: {abbreviations?: string[]; ordinals?: string[]};
  selectionLists?: {id?: string; displayValues?: boolean; options?: {value?: any; displayValue?: string}[]}[];
  views?: {id?: string; name?: string}[];
  timezone?: string;
  locale?: string;
}

export interface DocumentsAndLinksStemData<D = FilterDocument, L = FilterLinkInstance, S = FilterQueryStem> {
  stem: S;
  documents: D[];
  linkInstances: L[];
}

export interface DocumentsAndLinksData<D = FilterDocument, L = FilterLinkInstance, S = FilterQueryStem> {
  uniqueDocuments: D[];
  uniqueLinkInstances: L[];
  /** missing when the query has no stems and no fulltexts */
  dataByStems?: DocumentsAndLinksStemData<D, L, S>[];
}

/** The documents and link instances that meet the query. The permissions are not used (neither by 0.8.6). */
export declare function filterDocumentsAndLinksByQuery<D extends FilterDocument, L extends FilterLinkInstance>(
  documents: D[],
  collections: FilterCollection[],
  linkTypes: FilterLinkType[],
  linkInstances: L[],
  query: FilterQuery,
  collectionsPermissions: Record<string, any>,
  linkTypePermissions: Record<string, any>,
  constraintData: FilterConstraintData,
  includeChildren?: boolean,
  includeNonLinkedDocuments?: boolean
): {documents: D[]; linkInstances: L[]};

/** The documents and link instances that meet the query, unique and per stem of the query. */
export declare function filterDocumentsAndLinksDataByQuery<D extends FilterDocument, L extends FilterLinkInstance, Q extends FilterQuery = FilterQuery>(
  documents: D[],
  collections: FilterCollection[],
  linkTypes: FilterLinkType[],
  linkInstances: L[],
  query: Q,
  collectionsPermissions: Record<string, any>,
  linkTypePermissions: Record<string, any>,
  constraintData: FilterConstraintData,
  includeChildren?: boolean,
  includeNonLinkedDocuments?: boolean
): DocumentsAndLinksData<D, L, Q['stems'] extends (infer S)[] ? S : FilterQueryStem>;
