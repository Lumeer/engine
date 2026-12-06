# @lumeer/data-filters-kmp

The document filters of [@lumeer/data-filters](https://www.npmjs.com/package/@lumeer/data-filters) 0.8.6, built from
the Kotlin Multiplatform port in the Lumeer engine (`data-filters/`), the same code the engine filters with. Arguments
and results are those of 0.8.6:

```ts
import {filterDocumentsAndLinksByQuery, filterDocumentsAndLinksDataByQuery} from '@lumeer/data-filters-kmp';

const {documents, linkInstances} = filterDocumentsAndLinksByQuery(documents, collections, linkTypes, linkInstances, query,
  collectionsPermissions, linkTypePermissions, constraintData, includeChildren, includeNonLinkedDocuments);
const {uniqueDocuments, uniqueLinkInstances, dataByStems} = filterDocumentsAndLinksDataByQuery(/* the same arguments */);
```

- Collections and link types can have the constraints of @lumeer/data-filters (`createConstraint`) or plain
  `{type, config}` objects.
- The results contain the same document and link instance objects that were passed in; a query without stems and
  fulltexts returns the given arrays.
- The permissions are not used (neither by 0.8.6).

ES module, no dependencies. License: GPL-3.0-or-later. Source: https://github.com/Lumeer/engine/tree/devel/data-filters
