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
package io.lumeer.remote.rest;

import io.lumeer.api.model.AdminJob;
import io.lumeer.api.model.AdminOrganizationDetail;
import io.lumeer.api.model.AdminOrganizationsPage;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Payment;
import io.lumeer.api.model.Role;
import io.lumeer.api.model.ServiceLimits;
import io.lumeer.api.model.User;
import io.lumeer.api.model.UserCleanupLeftover;
import io.lumeer.api.model.UserCleanupPreview;
import io.lumeer.api.view.UserViews;
import io.lumeer.core.facade.AdminCleanupFacade;
import io.lumeer.core.facade.AdminFacade;

import com.fasterxml.jackson.annotation.JsonView;

import java.util.List;
import java.util.Set;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Administration of all organizations. Available only to the users listed in admin_user_emails.
 */
@RequestScoped
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Path("admin")
public class AdminService extends AbstractService {

   @Inject
   private AdminFacade adminFacade;

   @Inject
   private AdminCleanupFacade adminCleanupFacade;

   @GET
   @Path("organizations")
   public AdminOrganizationsPage getOrganizations(@QueryParam("search") final String search,
         @QueryParam("page") @DefaultValue("0") final int page,
         @QueryParam("pageSize") @DefaultValue("50") final int pageSize) {
      return adminFacade.getOrganizations(search, page, pageSize);
   }

   @GET
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}")
   public AdminOrganizationDetail getOrganization(@PathParam("organizationId") final String organizationId) {
      return adminFacade.getOrganization(organizationId);
   }

   @GET
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/serviceLimits")
   public ServiceLimits getServiceLimits(@PathParam("organizationId") final String organizationId) {
      return adminFacade.getServiceLimits(organizationId);
   }

   @GET
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/payments")
   public List<Payment> getPayments(@PathParam("organizationId") final String organizationId) {
      return adminFacade.getPayments(organizationId);
   }

   @POST
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/payments")
   public Payment createPayment(@PathParam("organizationId") final String organizationId, final Payment payment) {
      return adminFacade.createPayment(organizationId, payment);
   }

   @PUT
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/payments/{paymentId:[0-9a-fA-F]{24}}")
   public Payment updatePayment(@PathParam("organizationId") final String organizationId, @PathParam("paymentId") final String paymentId, final Payment payment) {
      return adminFacade.updatePayment(organizationId, paymentId, payment);
   }

   @DELETE
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/payments/{paymentId:[0-9a-fA-F]{24}}")
   public Response deletePayment(@PathParam("organizationId") final String organizationId, @PathParam("paymentId") final String paymentId) {
      adminFacade.deletePayment(organizationId, paymentId);

      return Response.ok().build();
   }

   @GET
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/users")
   @JsonView(UserViews.DefaultView.class)
   public List<User> getUsers(@PathParam("organizationId") final String organizationId) {
      return adminFacade.getUsers(organizationId);
   }

   @POST
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/users/{userId:[0-9a-fA-F]{24}}")
   @JsonView(UserViews.DefaultView.class)
   public User addUser(@PathParam("organizationId") final String organizationId, @PathParam("userId") final String userId) {
      return adminFacade.addUser(organizationId, userId);
   }

   @DELETE
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/users/{userId:[0-9a-fA-F]{24}}")
   public Response removeUser(@PathParam("organizationId") final String organizationId, @PathParam("userId") final String userId) {
      adminFacade.removeUser(organizationId, userId);

      return Response.ok().build();
   }

   @PUT
   @Path("organizations/{organizationId:[0-9a-fA-F]{24}}/users/{userId:[0-9a-fA-F]{24}}/roles")
   public Organization setUserRoles(@PathParam("organizationId") final String organizationId, @PathParam("userId") final String userId, final Set<Role> roles) {
      return adminFacade.setUserRoles(organizationId, userId, roles);
   }

   @GET
   @Path("users")
   @JsonView(UserViews.DefaultView.class)
   public List<User> searchUsers(@QueryParam("search") final String search) {
      return adminFacade.searchUsers(search);
   }

   @GET
   @Path("cleanup/organizations")
   public AdminJob getOrganizationsCleanup() {
      return adminCleanupFacade.getOrganizationsCleanup();
   }

   /**
    * Starts the deletion of all organizations without a login for the given number of months. It runs in background,
    * the progress is read with GET.
    */
   @POST
   @Path("cleanup/organizations")
   public AdminJob startOrganizationsCleanup(@QueryParam("monthsOld") final int months) {
      return adminCleanupFacade.startOrganizationsCleanup(months);
   }

   @GET
   @Path("cleanup/orphans")
   public AdminJob getOrphans() {
      return adminCleanupFacade.getOrphans();
   }

   /**
    * Starts the search for what deleted organizations, projects, tables and link types left behind. It runs in background,
    * the result is read with GET.
    */
   @POST
   @Path("cleanup/orphans")
   public AdminJob startOrphans(@QueryParam("remove") @DefaultValue("false") final boolean remove) {
      return adminCleanupFacade.startOrphans(remove);
   }

   @GET
   @Path("cleanup/users")
   public AdminJob getUsersCleanup() {
      return adminCleanupFacade.getUsersCleanup();
   }

   /**
    * Starts the deletion of all users who belong to no organization and did not log in for the given number of months.
    * It runs in background, the progress is read with GET.
    */
   @POST
   @Path("cleanup/users")
   public AdminJob startUsersCleanup(@QueryParam("monthsOld") @DefaultValue("12") final int months) {
      return adminCleanupFacade.startUsersCleanup(months);
   }

   /**
    * Tells which users the cleanup would delete now. Nothing is changed.
    */
   @GET
   @Path("cleanup/users/preview")
   public UserCleanupPreview getUsersCleanupPreview(@QueryParam("monthsOld") @DefaultValue("12") final int months) {
      return adminCleanupFacade.getUsersCleanupPreview(months);
   }

   /**
    * Lists the Auth0 identities of deleted users that were not deleted.
    */
   @GET
   @Path("cleanup/users/identities")
   public List<UserCleanupLeftover> getUsersCleanupLeftovers() {
      return adminCleanupFacade.getUsersCleanupLeftovers();
   }

   /**
    * Removes one identity from the list. The id is a parameter because it contains characters that do not fit in a path.
    */
   @DELETE
   @Path("cleanup/users/identities")
   public Response removeUsersCleanupLeftover(@QueryParam("authId") final String authId) {
      adminCleanupFacade.removeUsersCleanupLeftover(authId);

      return Response.ok().build();
   }

   /**
    * Empties the list of identities that were not deleted.
    */
   @DELETE
   @Path("cleanup/users/identities/all")
   public Response removeUsersCleanupLeftovers() {
      adminCleanupFacade.removeUsersCleanupLeftovers();

      return Response.ok().build();
   }
}
