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
package io.lumeer.core.facade;

import io.lumeer.api.model.Attribute;
import io.lumeer.api.model.Collection;
import io.lumeer.api.model.ConstraintType;
import io.lumeer.api.model.Document;
import io.lumeer.api.model.FileAttachment;
import io.lumeer.api.model.LinkInstance;
import io.lumeer.api.model.LinkType;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Project;
import io.lumeer.api.model.ResourceType;
import io.lumeer.core.adapter.FileAttachmentAdapter;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;
import io.lumeer.core.util.DocumentUtils;
import io.lumeer.core.util.LinkInstanceUtils;
import io.lumeer.core.util.LumeerS3Client;
import io.lumeer.engine.api.exception.InvalidValueException;
import io.lumeer.storage.api.dao.CollectionDao;
import io.lumeer.storage.api.dao.DataDao;
import io.lumeer.storage.api.dao.DocumentDao;
import io.lumeer.storage.api.dao.FileAttachmentDao;
import io.lumeer.storage.api.dao.LinkDataDao;
import io.lumeer.storage.api.dao.LinkInstanceDao;
import io.lumeer.storage.api.dao.LinkTypeDao;
import io.lumeer.storage.api.exception.ResourceNotFoundException;
import io.lumeer.storage.api.exception.StorageException;

import java.net.URI;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

@RequestScoped
public class FileAttachmentFacade extends AbstractFacade {

   private LumeerS3Client lumeerS3Client = null;

   @Inject
   private DefaultConfigurationProducer configurationProducer;

   @Inject
   private FileAttachmentDao fileAttachmentDao;

   @Inject
   private CollectionDao collectionDao;

   @Inject
   private LinkTypeDao linkTypeDao;

   @Inject
   private DocumentDao documentDao;

   @Inject
   private DataDao dataDao;

   @Inject
   private LinkInstanceDao linkInstanceDao;

   @Inject
   private LinkDataDao linkDataDao;

   private FileAttachmentAdapter adapter;

   @PostConstruct
   public void init() {
      lumeerS3Client = new LumeerS3Client(configurationProducer);
      adapter = new FileAttachmentAdapter(lumeerS3Client, fileAttachmentDao, configurationProducer.getEnvironment().name());
   }

   public List<FileAttachment> createFileAttachments(final List<FileAttachment> fileAttachments) {
      final Set<String> checkedParents = new HashSet<>();
      fileAttachments.forEach(fileAttachment -> {
         checkIsInWorkspaceOnCreation(fileAttachment);
         if (checkedParents.add(getParentKey(fileAttachment))) {
            checkParentOnCreation(fileAttachment);
         }
      });

      fileAttachments.forEach(this::setAttachmentMetadataOnCreation);

      return fileAttachmentDao.createFileAttachments(fileAttachments).stream()
                              .map(fileAttachment -> presignFileAttachment(fileAttachment, true))
                              .collect(Collectors.toList());
   }

   public FileAttachment createFileAttachment(final FileAttachment fileAttachment) {
      checkCanCreate(fileAttachment);

      setAttachmentMetadataOnCreation(fileAttachment);
      return presignFileAttachment(fileAttachmentDao.createFileAttachment(fileAttachment), true);
   }

   private void setAttachmentMetadataOnCreation(final FileAttachment fileAttachment) {
      fileAttachment.setCreatedBy(getCurrentUserId());
      fileAttachment.setCreationDate(ZonedDateTime.now());
   }

   public FileAttachment createFileAttachment(final FileAttachment fileAttachment, final byte[] data) {
      checkCanCreate(fileAttachment);

      return adapter.createFileAttachment(fileAttachment, data);
   }

   /**
    * Gets a file attachment of the current workspace for a signed-in user.
    * A public project gives no extra rights here, anonymous visitors use {@link #getPublicFileAttachment(String)}.
    *
    * @param fileAttachmentId ID of the file attachment.
    * @param write            true to get an upload link (needs the right to edit the parent record), false to get a download link (needs the right to read it).
    * @return The file attachment with its presigned link.
    */
   public FileAttachment getFileAttachment(final String fileAttachmentId, final boolean write) {
      final FileAttachment fileAttachment = findFileAttachmentInWorkspace(fileAttachmentId);

      if (write) {
         checkCanEdit(fileAttachment);
      } else {
         checkCanRead(fileAttachment);
      }

      return presignFileAttachment(fileAttachment, write);
   }

   /**
    * Gets a file attachment of the current public project with a download link, never an upload link.
    * The check does not depend on the caller: every record of a public project is readable, so the attachment
    * only has to belong to this project and to an existing record.
    *
    * @param fileAttachmentId ID of the file attachment.
    * @return The file attachment with its presigned download link.
    */
   public FileAttachment getPublicFileAttachment(final String fileAttachmentId) {
      if (!permissionsChecker.isPublic()) {
         throw fileAttachmentNotFound();
      }

      final FileAttachment fileAttachment = findFileAttachmentInWorkspace(fileAttachmentId);
      if (!parentRecordExists(fileAttachment)) {
         throw fileAttachmentNotFound();
      }

      return presignFileAttachment(fileAttachment, false);
   }

   /**
    * Lists the file attachments of a collection or a link type of the current public project, with download links.
    * As with {@link #getPublicFileAttachment(String)}, the check does not depend on the caller: the attachments
    * only have to belong to existing records of this project.
    *
    * @param resourceId Either collection or link type ID.
    * @param type       The type of file attachment.
    * @return The file attachments of the existing records, nothing when the project is not public.
    */
   public List<FileAttachment> getPublicFileAttachments(final String resourceId, final FileAttachment.AttachmentType type) {
      if (!permissionsChecker.isPublic()) {
         return List.of();
      }

      final List<FileAttachment> attachments = fileAttachmentDao.findAllFileAttachments(getOrganization(), getProject(), resourceId, type);
      if (attachments.isEmpty()) {
         return List.of();
      }

      final Set<String> parentIds = attachments.stream().map(FileAttachment::getDocumentId).collect(Collectors.toSet());
      final Set<String> existingParentIds = existingParentRecordIds(resourceId, type, parentIds);

      return attachments.stream()
                        .filter(fileAttachment -> existingParentIds.contains(fileAttachment.getDocumentId()))
                        .map(fileAttachment -> presignFileAttachment(fileAttachment, false))
                        .collect(Collectors.toList());
   }

   /**
    * Finds which of the given records exist in the given collection or link type of the current project.
    * Nothing exists in a collection or a link type that is missing itself.
    */
   private Set<String> existingParentRecordIds(final String resourceId, final FileAttachment.AttachmentType type, final Set<String> recordIds) {
      try {
         if (type.equals(FileAttachment.AttachmentType.DOCUMENT)) {
            final String collectionId = collectionDao.getCollectionById(resourceId).getId(); // fails for a missing collection
            return documentDao.getDocumentsByCollection(collectionId, recordIds)
                              .stream().map(Document::getId).collect(Collectors.toSet());
         } else {
            final String linkTypeId = linkTypeDao.getLinkType(resourceId).getId(); // fails for a missing link type
            return linkInstanceDao.getLinkInstances(recordIds)
                                  .stream().filter(linkInstance -> linkTypeId.equals(linkInstance.getLinkTypeId()))
                                  .map(LinkInstance::getId).collect(Collectors.toSet());
         }
      } catch (ResourceNotFoundException | StorageException | IllegalArgumentException e) {
         return Set.of();
      }
   }

   public List<FileAttachment> getAllFileAttachments(final String collectionId, final String documentId, final String attributeId, final FileAttachment.AttachmentType type) {
      if (type.equals(FileAttachment.AttachmentType.DOCUMENT)) {
         checkCanReadDocument(collectionId, documentId);
      } else {
         checkCanReadLinkInstance(collectionId, documentId);
      }

      return adapter.getAllFileAttachments(
                          getOrganization(),
                          getProject(),
                          collectionId, documentId, attributeId, type)
                    .stream()
                    .map(fa -> presignFileAttachment(fa, false))
                    .collect(Collectors.toList());
   }

   protected void duplicateFileAttachments(final String collectionId, final Map<String, String> sourceTargetIdMap, final FileAttachment.AttachmentType type) {
      // we don't have to check permissions because method is not called from service

      sourceTargetIdMap.forEach((sourceId, targetId) -> {
         List<FileAttachment> fileAttachments = fileAttachmentDao.findAllFileAttachments(
               getOrganization(),
               getProject(),
               collectionId, sourceId, type);

         fileAttachments.forEach(fa -> {
            final FileAttachment targetFileAttachment = new FileAttachment(fa);
            targetFileAttachment.setDocumentId(targetId);

            copyFileAttachment(fa, targetFileAttachment);
         });
      });
   }

   public List<FileAttachment> getAllFileAttachments(final String collectionId, final String documentId, final FileAttachment.AttachmentType type) {
      if (type.equals(FileAttachment.AttachmentType.DOCUMENT)) {
         checkCanReadDocument(collectionId, documentId);
      } else {
         checkCanReadLinkInstance(collectionId, documentId);
      }

      return fileAttachmentDao.findAllFileAttachments(
                                    getOrganization(),
                                    getProject(),
                                    collectionId, documentId, type)
                              .stream()
                              .map(fa -> presignFileAttachment(fa, false))
                              .collect(Collectors.toList());
   }

   /**
    * Lists the file attachments present in our database.
    * @param resourceId Either collection or link type ID.
    * @param type The type of file attachment.
    * @return Files present in our database for the specified collection or link type.
    */
   public List<FileAttachment> getAllFileAttachments(final String resourceId, final FileAttachment.AttachmentType type) {
      List<FileAttachment> attachments = fileAttachmentDao.findAllFileAttachments(getOrganization(), getProject(), resourceId, type)
                                                          .stream()
                                                          .map(fa -> presignFileAttachment(fa, false))
                                                          .collect(Collectors.toList());

      if (type.equals(FileAttachment.AttachmentType.DOCUMENT)) {
         return filterDocumentsAttachments(attachments, resourceId);
      } else {
         return filterLinkAttachments(attachments, resourceId);
      }
   }

   private List<FileAttachment> filterDocumentsAttachments(final List<FileAttachment> attachments, final String collectionId) {
      try {
         Collection collection = collectionDao.getCollectionById(collectionId);
         Set<String> documentIds = attachments.stream().map(FileAttachment::getDocumentId).collect(Collectors.toSet());
         List<Document> documents = documentDao.getDocumentsByCollection(collectionId, documentIds);
         Map<String, Document> documentsMap = DocumentUtils.loadDocumentsData(dataDao, collection, documents).stream().collect(Collectors.toMap(Document::getId, doc -> doc));

         return attachments.stream()
                           .filter(fileAttachment -> permissionsChecker.canReadDocument(collection, documentsMap.get(fileAttachment.getDocumentId())))
                           .collect(Collectors.toList());
      } catch (ResourceNotFoundException e) {
         return List.of();
      }
   }

   private List<FileAttachment> filterLinkAttachments(final List<FileAttachment> attachments, final String linkTypeId) {
      try {
         LinkType linkType = linkTypeDao.getLinkType(linkTypeId);
         Set<String> linkIds = attachments.stream().map(FileAttachment::getDocumentId).collect(Collectors.toSet());
         List<LinkInstance> linkInstances = linkInstanceDao.getLinkInstances(linkIds);
         Map<String, LinkInstance> linkInstanceMap = LinkInstanceUtils.loadLinkInstancesData(linkDataDao, linkType, linkInstances).stream().collect(Collectors.toMap(LinkInstance::getId, doc -> doc));

         return attachments.stream()
                           .filter(fileAttachment -> permissionsChecker.canReadLinkInstance(linkType, linkInstanceMap.get(fileAttachment.getDocumentId())))
                           .collect(Collectors.toList());
      } catch (ResourceNotFoundException e) {
         return List.of();
      }
   }

   /**
    * Renames the stored file attachment with the given ID. Only the ID and the file name are taken from the parameter.
    */
   public FileAttachment renameFileAttachment(final FileAttachment fileAttachment) {
      final FileAttachment storedFileAttachment = findFileAttachmentInWorkspace(fileAttachment.getId());
      checkCanEdit(storedFileAttachment);

      if (storedFileAttachment.getFileName().equals(fileAttachment.getFileName())) {
         return storedFileAttachment;
      }

      checkFileAttachmentName(fileAttachment);

      storedFileAttachment.setFileName(fileAttachment.getFileName());

      return fileAttachmentDao.updateFileAttachment(storedFileAttachment);
   }

   /**
    * Removes the file attachments of the current workspace with the given IDs. IDs that are not known in this workspace are skipped.
    */
   public void removeFileAttachments(final java.util.Collection<String> fileAttachmentIds) {
      final List<FileAttachment> fileAttachments = fileAttachmentDao.findFileAttachments(fileAttachmentIds).stream()
                                                                    .filter(this::isInWorkspace)
                                                                    .collect(Collectors.toList());

      final Set<String> checkedParents = new HashSet<>();
      fileAttachments.forEach(fileAttachment -> {
         if (checkedParents.add(getParentKey(fileAttachment))) {
            checkCanEdit(fileAttachment);
         }
      });

      adapter.removeFileAttachments(fileAttachments);
   }

   public void removeFileAttachment(final String fileAttachmentId) {
      final FileAttachment fileAttachment = findFileAttachmentInWorkspace(fileAttachmentId);
      checkCanEdit(fileAttachment);

      adapter.removeFileAttachment(fileAttachment);
   }

   /**
    * Removes the stored file attachment with the ID of the given one. Nothing else is taken from the parameter.
    */
   public void removeFileAttachment(final FileAttachment fileAttachment) {
      removeFileAttachment(fileAttachment.getId());
   }

   private FileAttachment presignFileAttachment(final FileAttachment fileAttachment, final boolean write) {
      if (!lumeerS3Client.isInitialized()) {
         return fileAttachment;
      }

      final String key = adapter.getFileAttachmentKey(fileAttachment);
      final URI uri = lumeerS3Client.presign(key, write);

      fileAttachment.setPresignedUrl(uri.toString());

      return fileAttachment;
   }

   /**
    * Lists the file attachments really present in the S3 bucket.
    *
    * @param collectionId ID of a collection.
    * @param documentId   ID of a document.
    * @param attributeId  ID of an attribute.
    * @param type         the type of file attachment.
    * @return Files present in S3 bucket for the specified collection, document and its attribute.
    */
   public List<FileAttachment> listFileAttachments(final String collectionId, final String documentId, final String attributeId, final FileAttachment.AttachmentType type) {
      if (!lumeerS3Client.isInitialized()) {
         return Collections.emptyList();
      }

      if (type.equals(FileAttachment.AttachmentType.DOCUMENT)) {
         checkCanReadDocument(collectionId, documentId);
      } else {
         checkCanReadLinkInstance(collectionId, documentId);
      }

      final String organizationId = getOrganization().getId();
      final String projectId = getProject().getId();

      return lumeerS3Client.listObjects(
            adapter.getFileAttachmentLocation(
                  organizationId,
                  projectId,
                  collectionId,
                  documentId,
                  attributeId,
                  type)
      ).stream().map(s3ObjectItem -> {
         final FileAttachment fileAttachment = new FileAttachment(organizationId, projectId, collectionId, documentId, attributeId, s3ObjectItem.getKey(), s3ObjectItem.getKey(), type);
         fileAttachment.setSize(s3ObjectItem.getSize());

         return fileAttachment;
      }).collect(Collectors.toList());
   }

   private FileAttachment copyFileAttachment(final FileAttachment sourceFileAttachment, final FileAttachment targetFileAttachment) {
      targetFileAttachment.setFileName(sourceFileAttachment.getFileName());
      setAttachmentMetadataOnCreation(targetFileAttachment);

      final FileAttachment result = fileAttachmentDao.createFileAttachment(targetFileAttachment);
      copyFileAttachmentData(sourceFileAttachment, result);

      return result;
   }

   private void copyFileAttachmentData(final FileAttachment sourceFileAttachment, final FileAttachment targetFileAttachment) {
      if (lumeerS3Client.isInitialized()) {
         lumeerS3Client.copyObject(adapter.getFileAttachmentKey(sourceFileAttachment), adapter.getFileAttachmentKey(targetFileAttachment));
      }
   }

   /**
    * Removes the files of all tables and link types of the project together with their records.
    */
   void removeAllFileAttachments(final Organization organization, final Project project) {
      // not checking access right - only have package access

      if (!adapter.removeAllFiles(adapter.getProjectLocation(organization.getId(), project.getId()))) {
         // the records are the only way to find the files later
         throw new IllegalStateException("Some files of project " + project.getId() + " could not be removed.");
      }

      fileAttachmentDao.removeAllFileAttachments(organization, project);
   }

   void removeAllFileAttachments(final String collectionId, final FileAttachment.AttachmentType type) {
      // not checking access right - only have package access

      removeFileAttachments(collectionId, null, null, type);

      fileAttachmentDao.removeAllFileAttachments(getOrganization(), getProject(), collectionId, type);
   }

   public void removeAllFileAttachments(final String collectionId, final String attributeId, final FileAttachment.AttachmentType type) {
      // not checking access right - only have package access

      removeFileAttachments(collectionId, null, attributeId, type);

      fileAttachmentDao.removeAllFileAttachments(getOrganization(), getProject(), collectionId, attributeId, type);
   }

   private void removeFileAttachments(final String collectionId, final String documentId, final String attributeId, final FileAttachment.AttachmentType type) {
      if (lumeerS3Client.isInitialized()) {
         final String organizationId = getOrganization().getId();
         final String projectId = getProject().getId();

         adapter.removeFileAttachments(adapter.getFileAttachmentLocation(
                     organizationId,
                     projectId,
                     collectionId,
                     documentId,
                     attributeId,
                     type
               )
         );
      }
   }

   private boolean isInWorkspace(final FileAttachment fileAttachment) {
      final Organization organization = getOrganization();
      final Project project = getProject();

      return organization != null && project != null
            && Objects.equals(organization.getId(), fileAttachment.getOrganizationId())
            && Objects.equals(project.getId(), fileAttachment.getProjectId());
   }

   /**
    * Finds the stored file attachment. File attachments are stored for all workspaces together,
    * so one from another workspace must look the same as one that does not exist.
    */
   private FileAttachment findFileAttachmentInWorkspace(final String fileAttachmentId) {
      FileAttachment fileAttachment = null;
      if (fileAttachmentId != null) {
         try {
            fileAttachment = fileAttachmentDao.findFileAttachment(fileAttachmentId);
         } catch (IllegalArgumentException e) {
            // not a valid ID, the storage cannot parse it
         }
      }

      if (fileAttachment == null || !isInWorkspace(fileAttachment)) {
         throw fileAttachmentNotFound();
      }

      return fileAttachment;
   }

   private ResourceNotFoundException fileAttachmentNotFound() {
      return new ResourceNotFoundException(ResourceType.DOCUMENT);
   }

   private void checkCanCreate(final FileAttachment fileAttachment) {
      checkIsInWorkspaceOnCreation(fileAttachment);
      checkParentOnCreation(fileAttachment);
   }

   private void checkIsInWorkspaceOnCreation(final FileAttachment fileAttachment) {
      if (!isInWorkspace(fileAttachment)) {
         throw new InvalidValueException("The file attachment does not belong to the current workspace.");
      }
   }

   private void checkParentOnCreation(final FileAttachment fileAttachment) {
      checkCanEdit(fileAttachment);

      if (!parentRecordExists(fileAttachment)) {
         throw new InvalidValueException("The record of the file attachment does not belong to the given collection or link type.");
      }
   }

   // identifies the parent record, so that it is checked just once for several file attachments
   private String getParentKey(final FileAttachment fileAttachment) {
      return fileAttachment.getAttachmentType() + "/" + fileAttachment.getCollectionId() + "/" + fileAttachment.getDocumentId();
   }

   private boolean parentRecordExists(final FileAttachment fileAttachment) {
      try {
         if (fileAttachment.getAttachmentType().equals(FileAttachment.AttachmentType.DOCUMENT)) {
            final Collection collection = collectionDao.getCollectionById(fileAttachment.getCollectionId());
            return collection.getId().equals(documentDao.getDocumentById(fileAttachment.getDocumentId()).getCollectionId());
         } else {
            final LinkType linkType = linkTypeDao.getLinkType(fileAttachment.getCollectionId());
            return linkType.getId().equals(linkInstanceDao.getLinkInstance(fileAttachment.getDocumentId()).getLinkTypeId());
         }
      } catch (ResourceNotFoundException | StorageException | IllegalArgumentException e) {
         return false;
      }
   }

   private void checkCanEdit(final FileAttachment fileAttachment) {
      if (fileAttachment.getAttachmentType().equals(FileAttachment.AttachmentType.DOCUMENT)) {
         checkCanEditDocument(fileAttachment.getCollectionId(), fileAttachment.getDocumentId());
      } else {
         checkCanEditLinkInstance(fileAttachment.getCollectionId(), fileAttachment.getDocumentId());
      }
   }

   private void checkCanRead(final FileAttachment fileAttachment) {
      if (fileAttachment.getAttachmentType().equals(FileAttachment.AttachmentType.DOCUMENT)) {
         checkCanReadDocument(fileAttachment.getCollectionId(), fileAttachment.getDocumentId());
      } else {
         checkCanReadLinkInstance(fileAttachment.getCollectionId(), fileAttachment.getDocumentId());
      }
   }

   private void checkCanEditDocument(final String collectionId, final String documentId) {
      Collection collection = collectionDao.getCollectionById(collectionId);
      Document document = DocumentUtils.loadDocumentWithData(documentDao, dataDao, documentId);

      permissionsChecker.checkEditDocument(collection, document);
   }

   private void checkCanReadDocument(final String collectionId, final String documentId) {
      Collection collection = collectionDao.getCollectionById(collectionId);
      Document document = DocumentUtils.loadDocumentWithData(documentDao, dataDao, documentId);

      permissionsChecker.checkReadDocument(collection, document);
   }

   private void checkCanEditLinkInstance(final String linkTypeId, final String linkInstanceId) {
      LinkType linkType = linkTypeDao.getLinkType(linkTypeId);
      LinkInstance linkInstance = LinkInstanceUtils.loadLinkInstanceWithData(linkInstanceDao, linkDataDao, linkInstanceId);

      permissionsChecker.checkEditLinkInstance(linkType, linkInstance);
   }

   private void checkCanReadLinkInstance(final String linkTypeId, final String linkInstanceId) {
      LinkType linkType = linkTypeDao.getLinkType(linkTypeId);
      LinkInstance linkInstance = LinkInstanceUtils.loadLinkInstanceWithData(linkInstanceDao, linkDataDao, linkInstanceId);

      permissionsChecker.checkReadLinkInstance(linkType, linkInstance);
   }

   private void checkFileAttachmentName(final FileAttachment fileAttachment) {
      if (fileAttachment.getFileName() == null || "".equals(fileAttachment.getFileName())) {
         throw new StorageException("Cannot store a FileAttachment with an empty file name");
      }
   }
}
